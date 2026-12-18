"""Isolated checks for both verified copies. No module, network or real PID operations."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile

from test_network_batch import CLI, FIXTURE, GENERATOR, functions

RESTART = GENERATOR.replace('prepare_network_runner "$1"\n', 'prepare_restart_runner "$1"\n')


def checks(network, restart, rounds):
    # Extract only the functions, never run the module's entry points.
    helpers = functions(network)
    helpers = helpers[helpers.index('sv_net_term() ('):]
    layout = network[network.index('        sv_install_layout() {'):network.index('        sv_net_setup\n',network.index('        sv_install_layout() {'))]
    assert 'append_unique_rule ' not in layout and layout.count('sv_net_append ') == 4
    roles = restart[restart.index('sv_serial_snapshot() {'):restart.index('\nensure_default_config\n')]
    assert 'sv_search_roles vacant' in restart and 'sv_lists_unchanged || sv_prepare_lists' in restart
    assert 'sv_net_term "$_nfqws_pid"' in network and 'cleanup_test_runtime || return 1' in network
    assert 'sleep 2\n        if ! pid_is_running' in network
    roles = roles.replace('/proc/sys/kernel/random/boot_id', 'test-boot')
    return helpers + layout + roles + f'\nrounds={rounds}\n' + MOCK


MOCK = r'''
CHAIN_ZAPRET_PRE=INTEST
CHAIN_ZAPRET_POST=OUTTEST
_tcp_ports="80 443"
_udp_ports=443
HAS_IP6_NFQUEUE=1
# Simulate a platform rejecting range rules in the existing reuse tests.
sv_test_append() { append_unique_rule "$@"; }
append_unique_rule() {
    added=$((added+1))
    case "$ranges:$7" in
        reject:*-*|mixed:19294-*) return 1 ;;
    esac
    [ "$fail_add" != yes ]
}
cleanup_zapret_firewall() { cleaned=$((cleaned+1)); }
ensure_zapret_firewall_base() { bases=$((bases+1)); }
fake_table() {
    [ "$unreadable" != yes ] || return 1
    [ "$foreign" != yes ] || echo '-A PREROUTING -j OTHER'
    echo '-A PREROUTING -j INTEST'
    echo '-A POSTROUTING -j OUTTEST'
    if [ "$1" = v6 ]; then
        [ "$changed" != yes ] || echo '-A SECOND -j OTHER'
        [ "$HAS_IP6_NFQUEUE" = 1 ] || return 0
    fi
    [ "$partial" != yes ] || return 0
    for port in $_tcp_ports $_udp_ports; do
        case "${view:-$ranges}:$port" in reject:*-*|mixed:19294-*) continue;; esac
        echo "-A INTEST --sport $port"
        echo "-A OUTTEST --dport $port"
    done
}
iptables() { fake_table v4; }
ip6tables() { fake_table v6; }
added=0; cleaned=0; bases=0; i=0; reused=0
while [ "$i" -lt "$rounds" ]; do
    sv_net_setup || exit 10
    i=$((i+1)); reused=$((reused+sv_reused))
done
[ "$reused" = "$((rounds-1))" ] && [ "$added:$cleaned:$bases" = 12:0:0 ] || exit 11
echo "$rounds setups with stable rules, $reused verified reuses"
changed=yes
sv_net_setup
[ "$sv_reused:$added:$cleaned:$bases" = 0:24:1:1 ] || exit 12
_tcp_ports="80 8080"
sv_net_setup
[ "$sv_reused:$added:$cleaned:$bases" = 0:36:2:2 ] || exit 13
_iCBr=changed
sv_net_setup
[ "$sv_reused:$added:$cleaned:$bases" = 0:48:3:3 ] || exit 14
HAS_IP6_NFQUEUE=0
sv_net_setup
[ "$sv_reused:$added:$cleaned:$bases" = 0:54:4:4 ] || exit 15
sv_net_setup; [ "$sv_reused" = 1 ] || exit 16
unreadable=yes
sv_net_setup
[ "$sv_reused:$sv_plan_saved:$sv_tables_saved" = 0:: ] || exit 17
unreadable=no; partial=yes
sv_net_setup; [ "$sv_reused:$sv_plan_saved" = 0: ] || exit 18
partial=no; fail_add=yes
sv_net_setup; [ "$sv_reused:$sv_plan_saved" = 0: ] || exit 19
fail_add=no; foreign=yes
sv_net_setup; [ "$sv_reused:$sv_plan_saved" = 0: ] || exit 20
foreign=no
sv_net_setup; [ "$sv_reused" = 0 ] || exit 21
sv_net_clear; [ -z "$sv_plan_saved$sv_tables_saved" ] || exit 22

# The catalog has two ranges. Rejecting both must still cause all four
# attempts on each IPv4 strategy. Accepting just one forces a full rebuild.
_udp_ports="443 19294-19344 50000-50100"
ranges=reject; added=0
sv_net_setup
[ "$sv_scope:$added" = single:10 ] || exit 50
sv_net_setup
[ "$sv_reused:$added" = 1:14 ] || exit 51
ranges=mixed
sv_net_setup
[ "$sv_reused:$sv_plan_saved" = 0: ] || exit 52
sv_net_clear; ranges=ok
sv_net_setup
[ "$sv_scope" = all ] || exit 53
sv_net_setup; [ "$sv_reused" = 1 ] || exit 54
# Support changes after the snapshot. All previous rules are discarded.
sv_net_clear; ranges=reject; sv_net_setup
view=reject; ranges=ok; added=0
sv_net_setup
[ "$sv_reused:$added" = 0:14 ] || exit 55

# No signals or sleeping. Simulate a changed process identity, a fast exit and a hang.
sv_signal() { echo "$1"; }
sv_role() { echo "$tick"; }
sv_tick() { echo "$tick"; }
sv_term_child() { echo serial; }
sleep() { echo "wait $1"; case "$stop" in quick) tick=42;; old) return 1;; esac; }
tick=41
[ -z "$(sv_net_term 123 40 engine)" ] || exit 23
stop=quick
[ "$(sv_net_term 123 41 engine)" = "$(printf 'TERM\nwait 0.1')" ] || exit 24
stop=old
[ "$(sv_net_term 123 41 engine)" = "$(printf 'TERM\nwait 0.1\nserial')" ] || exit 25
stop=hang
sv_net_term 123 41 engine > waits && exit 26
awk '/^TERM/{term++} /^wait/{if (kill) b+=$2; else a+=$2} /^KILL/{kill++}
     END{exit !(term==1 && kill==1 && a==3 && b==2)}' waits || exit 27

SV_RESTART_DIR=$PWD
sv_members() { echo "$1:123:41"; [ "$1" != "$bad" ]; }
sv_has() { [ "$1" != "$unknown" ] || return 2; [ "$1" = "$busy" ]; }
[ "$(sv_snapshot all)" = "$(sv_serial_snapshot all)" ] || exit 30
[ "$(sv_snapshot partial)" = "$(sv_serial_snapshot partial)" ] || exit 31
sv_search_roles vacant runner resolver engine dns || exit 32
busy=dns
sv_search_roles vacant runner resolver engine dns && exit 33
busy=; unknown=engine
sv_search_roles vacant runner resolver engine dns && exit 34
bad=resolver
sv_search_roles scan runner resolver engine dns && exit 35
[ "$(sv_snapshot all)" = "$(sv_serial_snapshot all)" ] || exit 36

# Only the read-only, unchanged case is eligible for parallel list validation.
SERVICE_DIR=$PWD
echo current > test-boot
pool=$PWD/sv-list-cache
mkdir -p "$pool" || exit 40
sv_list_vars() { key=source; slot="$pool/$1"; dest="$slot/local"; }
sv_list_ok() { [ -s "$2" ]; }
sv_existing_list() { sv_list_ok "$1" "$dest"; }
digest=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
for id in general cloaking names ips ipset; do
    mkdir -p "$pool/$id" || exit 41
    echo content > "$pool/$id/local"
    echo "source $digest" > "$pool/used-$id"
    echo "old $digest" > "$pool/$id/ready"
done
sv_lists_unchanged || exit 42
echo "source stale" > "$pool/used-names"
sv_lists_unchanged && exit 43
echo "source $digest" > "$pool/used-names"
echo "old broken" > "$pool/names/ready"
sv_lists_unchanged && exit 44
rm "$pool/names/ready"
sv_lists_unchanged || exit 45
: > "$pool/ips/local"
sv_lists_unchanged && exit 46
echo "Changed inputs, incomplete snapshots, PID reuse, stop deadlines, role errors, stale lists OK"
'''


def verify(fixture):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        mod = root / 'mod'
        shutil.copytree(fixture, mod)
        env = dict(os.environ, POCKET_TV_MODULE=str(mod), POCKET_TV_BASE=tmp, POCKET_TV_SHELL='/bin/sh')
        result = []
        gen, out = root / 'gen.sh', root / 'out.sh'
        for script in [GENERATOR, RESTART]:
            gen.write_text(script)
            subprocess.run(['/bin/sh', gen, out], env=env, check=True)
            result.append(out.read_text())
        for part in [mod / item for item in FIXTURE] + [gen]:
            data = part.read_bytes()
            if part == gen:
                changed = data.replace(b'sv_confirm_list "$id"', b'sv_confirm_list "other"')
            elif part.name == 'module.prop':
                changed = data.replace(b'v74-sv1', b'v74-other').replace(b'v74-sv2', b'v74-other')
            else:
                changed = data + b'\n'
            assert changed != data
            part.write_bytes(changed)
            assert subprocess.run(['/bin/sh', gen, out], env=env).returncode != 0, part
            part.write_bytes(data)
        stock = (mod / CLI).read_text()
        assert result[1].count('sv_mark_restart') == 7
        assert stock[stock.index('    # Poll for readiness'):stock.index('restart_service()')] in result[1]
        (root / 'checks.sh').write_text(checks(*result, 300))
        subprocess.run(['/bin/sh', 'checks.sh'], cwd=root, check=True, timeout=90)


if __name__ == '__main__':
    verify(Path(sys.argv[1]))
