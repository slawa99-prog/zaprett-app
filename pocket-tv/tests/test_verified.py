"""Generate both verified runners. No Android operations or outbound requests."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

import test_network_batch as net
import test_switches as switches

PROBES = r"""
CHAIN_ZAPRET_PRE=PRE
CHAIN_ZAPRET_POST=POST
HAS_IP6_NFQUEUE=0
IPT_LOCK_WAIT=
sv_scope=all
TEST_CURL=reply
TEST_DEBUG=0
TEST_TARGET_URLS="https://www.youtube.com https://youtu.be https://i.ytimg.com https://redirector.googlevideo.com"
SV_NET_WORK=$PWD
SV_NET_HOSTS=4
sv_net_live() { return 0; }
sv_net_clear() { :; }
sv_net_setup() { :; }
ensure_zapret_firewall_base() { echo fix >> fixes; }
sv_baseline() { return 0; }
sv_traffic() { [ "$mode" != stale ]; }
iptables() {
    [ "$mode" != missing ] || return 1
    [ "$mode" != fix ] || [ -s fixes ] || return 1
    printf '%s\n' '-A PREROUTING -j PRE' '-A POSTROUTING -j POST'
    printf '%s\n' '-A PRE -p tcp --sport 443 -j NFQUEUE --queue-num 200'
    printf '%s\n' "-A POST -p tcp -m multiport --dports 80,443 -j NFQUEUE --queue-num $queue"
}
reply() {
    echo call >> calls
    case "$mode:$sv_attempt:$sv_url_idx:$sv_tls" in
        partial:1:1:12) echo 503;;
        partial:2:*) echo 502;;
        zero:1:*) echo 503;;
        blocked:*) echo 429;;
        denied:*) echo 403;;
        *) echo 200;;
    esac
}
check() {
    mode=$1; queue=200; sv_good=; : > calls; : > fixes
    [ "$mode" != wrong ] || queue=201
    sv_verified_measure
    rc=$?
    [ "$rc" = "$2" ] && [ "$(wc -l < calls)" -eq "$3" ] &&
      [ "$(wc -l < fixes)" -eq "$4" ] && [ "$sv_good" = "$5" ] ||
      { echo "unexpected $mode rc=$rc score=$sv_good"; exit 11; }
}
check ok 0 12 0 12
check missing 2 0 1 ""
check fix 0 12 1 12
check wrong 2 0 1 ""
check stale 2 24 1 12
check zero 0 24 0 12
check partial 0 24 0 0
check blocked 0 12 0 0
check denied 0 12 0 6
sv_http_ok https://i.ytimg.com/ 404 || exit 12
sv_http_ok https://i.ytimg.com/file 404 && exit 13
sv_http_ok https://www.youtube.com 503 && exit 14
sv_http_ok https://www.youtube.com 000 && exit 15
sv_http_ok https://www.youtube.com 302 || exit 16
[ "$(printf '%s\n' A B A_z2 | sv_pair_order)" = "$(printf '%s\n' A A_z2 B)" ] || exit 17
sv_interfaces='eth0 wlan0'
append_unique_rule() { printf '%s\n' "$*"; }
sv_test_append iptables mangle POST -p tcp --dport 100-105 -j NFQUEUE > args
grep -q -- '--dport 100:105 -o eth0' args && grep -q -- '--dport 100:105 -o wlan0' args || exit 18
sv_test_append iptables mangle PRE -p tcp --sport 443 -j NFQUEUE | grep -q -- '--sport 443 -i eth0' || exit 19
echo "Verified retries, rule visibility, packet loss, HTTP status, port ranges and interface scope"
"""
QUEUE = r"""
printf '200 13 0 2 65535 0 0 100 1\n' > queue
sv_baseline || exit 20
sv_traffic && exit 21
for sample in "13 0 0" "16 0 0" "13 1 0" "13 0 1"; do
    set -- $sample
    printf '200 %s 0 2 65535 %s %s 101 1\n' "$1" "$2" "$3" > queue
    if sv_traffic; then [ "$sample" = "13 0 0" ] || exit 22
    else [ "$sample" != "13 0 0" ] || exit 23; fi
done
: > queue
sv_baseline && exit 24
rm queue
CHAIN_ZAPRET_POST=POST
HAS_IP6_NFQUEUE=0
iptables() { echo "-A POST -p tcp --dport 443 -j NFQUEUE --queue-num 200 -c $pk 300"; }
pk=100
sv_baseline || exit 25
sv_traffic && exit 26
pk=101
sv_traffic || exit 27
echo "Queue peer, sequence, both drop counters and fallback verified"
"""

def verify(mod):
    with tempfile.TemporaryDirectory() as tmp:
        folder=Path(tmp)
        env=dict(os.environ,POCKET_TV_MODULE=str(mod.resolve()),POCKET_TV_BASE=tmp,POCKET_TV_SHELL='/bin/sh')
        for src in [net.GENERATOR,switches.RESTART]:
            g=folder/'generator.sh'
            g.write_text(src)
            runner=folder/'derived.sh'
            subprocess.run(['sh',g,runner],env=env,check=True)
            if src == net.GENERATOR:
                assert 'sv_skip_native ' not in runner.read_text()
                code=net.functions(runner.read_text()).replace('/proc/net/netfilter/nfnetlink_queue','queue')
                for checks in [PROBES,QUEUE]:
                    subprocess.run(['sh','-c',code+checks],cwd=folder,check=True,timeout=35)
    switches.verify(mod)

if __name__ == '__main__':
    verify(Path(sys.argv[1]))
    with tempfile.TemporaryDirectory() as tmp:
        mod=Path(tmp)/'mod'
        net.prepare(Path(sys.argv[2]),net.PROJECT/'module/v74-sv2/v74-sv2.patch',mod)
        verify(mod)
