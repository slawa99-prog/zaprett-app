"""Simulate failed writes, user edits and cleanup on private files only."""
from pathlib import Path
import tempfile
import subprocess
import sys
import zipfile

checks = r'''
MODPATH="$PWD"
STATE_DIR="$PWD"
mkdir config
. ./sv-settings.sh || exit 1
settings() {
    [ "$2" = global ] || return 1
    case "$1" in
      get) cat "$3";;
      put) [ "$deny" != 1 ] && echo "$4" > "$3";;
      delete) [ "$deny" != 1 ] && echo null > "$3";;
    esac
}
echo hostname > private_dns_mode
echo null > tether_offload_disabled
sv_setting private_dns_mode off set || exit 2
sv_setting tether_offload_disabled 1 set || exit 3
[ "$(cat private_dns_mode)" = off ] && [ "$(cat tether_offload_disabled)" = 1 ] || exit 4
deny=1
sv_setting private_dns_mode off restore && exit 5
[ "$(cat config/sv-default-private_dns_mode)" = hostname ] || exit 6
deny=0
sv_setting private_dns_mode off restore || exit 7
sv_setting tether_offload_disabled 1 restore || exit 8
[ "$(cat private_dns_mode)" = hostname ] && [ "$(cat tether_offload_disabled)" = null ] || exit 9
sv_setting private_dns_mode off set || exit 10
echo opportunistic > private_dns_mode
sv_setting private_dns_mode off set || exit 11
sv_setting private_dns_mode off restore || exit 12
[ "$(cat private_dns_mode)" = opportunistic ] || exit 13
rm config/sv-default-private_dns_mode
sv_setting private_dns_mode off restore || exit 14
[ "$(cat private_dns_mode)" = opportunistic ] || exit 15
echo "Global values, refusal, retry, missing state and user changes OK"
sysctl_state_file() { echo "$STATE_DIR/$1.state"; }
write_sysctl_value() {
    case "$write" in
        fail) return 1;;
        noop) return 0;;
        ok) echo "$2" > current;;
    esac
}
read_sysctl_value() { cat current; }
echo 1 > current
echo 10 > backlog.state
for write in fail noop; do
    restore_managed_sysctl backlog mock && exit 16
    [ "$(cat backlog.state)" = 10 ] || exit 17
    sv_rollback_done && exit 18
done
write=ok
restore_managed_sysctl backlog mock && sv_rollback_done || exit 19
[ ! -f backlog.state ] && [ "$(cat current)" = 10 ] || exit 20
echo "Kernel write failure, silent refusal and confirmed rollback OK"
ensure_ipt_lock_wait() { :; }
CHAIN_ZAPRET_PRE=A1; CHAIN_ZAPRET_POST=A2; CHAIN_DNSCRYPT_REDIRECT=B1
CHAIN_DNSCRYPT_FORWARD=B2; CHAIN_DNSCRYPT_OUTPUT=B3; CHAIN_ZAPRET_QUIC=ZC
iptables() {
    [ "$mode" != unreadable ] || return 1
    echo '-P INPUT ACCEPT'
    [ "$mode" != stale ] || echo '-A PREROUTING -j A1'
}
ip6tables() { iptables "$@"; }
cleanup_zapret_firewall() { echo A >> trace; }
cleanup_dnscrypt_firewall() { echo B >> trace; }
cleanup_quic_block() { echo C >> trace; }
mode=empty; sv_clean_tables
[ ! -f trace ] || exit 21
mode=stale; sv_clean_tables
[ "$(cat trace)" = A ] || exit 22
: > trace
mode=unreadable; sv_clean_tables
[ "$(cat trace)" = "$(printf 'A\nB\nC')" ] || exit 23
echo "Only skip duplicate cleanup when readable and empty"
'''
with tempfile.TemporaryDirectory() as folder, zipfile.ZipFile(sys.argv[1]) as pkg:
    source=pkg.read('sv-process.sh').decode()
    isolated=source[source.index('restore_managed_sysctl() ('):source.index('# Shared by the native')]
    Path(folder, 'sv-settings.sh').write_bytes(pkg.read('sv-settings.sh'))
    subprocess.run(['/bin/sh','-c',isolated+checks],cwd=folder,check=True,timeout=10)
