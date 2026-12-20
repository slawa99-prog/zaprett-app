"""Isolated checks for both verified copies. No module, network or real PID operations."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile

from test_network_batch import CLI, FIXTURE, GENERATOR, functions

RESTART = GENERATOR.replace('prepare_network_runner "$1"\n', 'prepare_restart_runner "$1"\n')



def handoff_checks(network, process):
    # Use the exact tail of the generated command, and only the read-only
    # identity helper of the real module. No DNS, firewall or actual service.
    tick = process[process.index('sv_tick() ('):process.index('sv_role() (')]
    helper = network[network.index('sv_net_handoff() ('):network.index('test_command() {')]
    tail = network[network.index('    sv_net_handoff || cleanup_test_runtime'):].split('\n}',1)[0]
    return tick + helper + r'''
SV_NET_WORK=$PWD
RESULT_FILE=$PWD/temporary
cleanup_test_runtime() { echo local > fallback; }
finish_test() {
''' + tail + r'''
}
if [ "$1" = child ]; then
    _nfqws_pid=; _nfqws_tick=; _probe_pids=; sv_measured=1; TEST_RESTORE_STACK=0
    case "$2" in
        bad-tick) SV_NET_TICK=old ;;
        wrong-parent) SV_NET_OWNER=1 ;;
        busy) _probe_pids=33 ;;
        engine) _nfqws_tick=12 ;;
        restore) TEST_RESTORE_STACK=1 ;;
        empty) sv_measured=0 ;;
    esac
    finish_test
    exit $?
fi
SV_NET_OWNER=$$
SV_NET_TICK=$(sv_tick "$$") || exit 10
export SV_NET_OWNER SV_NET_TICK
for scenario in normal bad-tick wrong-parent busy engine restore empty; do
    rm -f fallback handoff
    touch temporary
    sh "$0" child "$scenario"
    rc=$?
    if [ "$scenario" = empty ]; then [ "$rc" != 0 ] || exit 11
    else [ "$rc" = 0 ] || exit 12; fi
    if [ "$scenario" = normal ]; then
        [ -f handoff ] && [ ! -e fallback ] && [ ! -e temporary ] || exit 13
    else
        [ ! -e handoff ] && [ -f fallback ] || exit 14
    fi
done
rm -f temporary fallback handoff
echo "Network handoff checked with live, stale and ineligible owners"
'''


def stop_checks(restart):
    # Exercise the actual session boundary. Never load the module or send
    # a signal to a service. Only a disposable child sleep can be terminated.
    guard = restart[restart.index('sv_elapsed() {'):restart.index('sv_published() {')]
    assert 'sv_elapsed "$sw_start" 60' in guard
    guard = guard.replace('sv_elapsed "$sw_start" 60', 'sv_elapsed "$sw_start" 1').replace('while sleep 3;', 'while sleep 1;')
    return r'''
export SV_STOP_SHELL="$(command -v sh)" SV_STOP_TARGET=alt3_182
export MODPATH="$PWD/mock" CURRENT_STRATEGY_FILE="$PWD/selected"
stop_module_service() {
    command -v sv_poll_stop >/dev/null || return 1
    echo "$1:${sw_dir##*/}" >> "$SV_RESTART_DIR/calls"
    echo processes > "$sw_dir/phase"
    case "$CASE:${sw_dir##*/}" in
        slow:first|twice:*|foreign:first|tables:*)
            if [ "$CASE" = foreign ]; then echo external > "$CURRENT_STRATEGY_FILE"; fi
            if [ "$CASE" = tables ]; then echo tables > "$sw_dir/phase"; fi
            ( sleep 12; echo orphan > "$SV_RESTART_DIR/leak" ) &
            echo "$!" > "$sw_dir/child"
            wait "$!"
            return 1 ;;
        failed:*) return 1 ;;
    esac
    sv_a=1; sv_b=2; sv_c=3; sv_d=4
    return 0
}
''' + guard + r'''
for CASE in ok slow twice failed foreign tables; do
    export CASE SV_RESTART_DIR="$PWD/guard-$CASE"
    mkdir "$SV_RESTART_DIR" || exit 91
    echo "$SV_STOP_TARGET" > "$CURRENT_STRATEGY_FILE"
    if sv_guarded_stop; then
        case "$CASE" in ok|slow) :;; *) exit 92;; esac
        [ ! -e "$SV_RESTART_DIR/stopping" ] && [ "$(cat "$SV_RESTART_DIR/stop")" = '1 2 3 4' ] || exit 93
    else
        case "$CASE" in ok|slow) exit 94;; esac
        [ -f "$SV_RESTART_DIR/stopping" ] || exit 95
    fi
    calls=$(cat "$SV_RESTART_DIR/calls")
    case "$CASE" in
        slow|twice) [ "$calls" = "$(printf ':first\n:serial')" ] || exit 96 ;;
        *) [ "$calls" = ':first' ] || exit 97 ;;
    esac
    for x in "$SV_RESTART_DIR"/*/child; do
        [ -e "$x" ] || continue
        read -r child < "$x" || exit 98
        if [ -e "/proc/$child/stat" ] && read -r line < "/proc/$child/stat"; then
            set -- ${line##*) }
            [ "$1" = Z ] || [ "$1" = X ] || exit 99
        fi
    done
    [ ! -e "$SV_RESTART_DIR/leak" ] || exit 100
done
# No isolated session can be claimed by an ordinary subprocess.
sh "$0" sv-stop-worker first && exit 101
echo 'Stop deadline, one serial retry, no surviving child, rollback and identity gates OK'
'''



def checks(network, restart, rounds):
    # Extract only the functions, never run the module's entry points.
    helpers = functions(network)
    helpers = helpers[helpers.index('sv_net_term() ('):]
    layout = network[network.index('        sv_install_layout() {'):network.index('        sv_net_setup\n',network.index('        sv_install_layout() {'))]
    assert 'append_unique_rule ' not in layout and layout.count('sv_net_append ') == 4
    roles = restart[restart.index('sv_serial_snapshot() {'):restart.index('\nensure_default_config\n')]
    assert 'sv_search_roles vacant' in restart and 'sv_prepare_connected || return 1' in restart
    assert 'sv_net_term "$_nfqws_pid"' in network and 'cleanup_test_runtime || return 1' in network
    assert 'sleep 2\n        if ! pid_is_running' in network
    roles = roles.replace('/proc/sys/kernel/random/boot_id', 'test-boot')
    roles = roles.replace('/proc/$st_pid', 'task/$st_pid').replace('/proc/uptime', 'uptime')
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
RUN_DIR=$PWD
ZAPRET_PID_FILE=$PWD/runner.pid
NFQWS_PID_FILE=$PWD/engine.pid
DNSCRYPT_SUP_PID_FILE=$PWD/resolver.pid
DNSCRYPT_PID_FILE=$PWD/dns.pid
echo '20.00 0' > uptime
sv_named() {
    [ "$1" != "$bad" ] || return 2
    [ "$1" = "$busy" ] || [ "$busy" = all ] || return 1
    printf '123\n123\nbad\n0\n456\n'
}
sv_role() { [ "$1" = 123 ] && echo 41; }
sv_members() { echo "$1:123:41"; }
busy=all
echo 123 > "$ZAPRET_PID_FILE"
[ "$(sv_snapshot all)" = "$(sv_serial_snapshot all)" ] || exit 30
[ "$(sv_snapshot partial)" = "$(sv_serial_snapshot partial)" ] || exit 31
busy=
sv_search_roles vacant runner resolver engine dns && exit 32
echo 456 > "$ZAPRET_PID_FILE"
sv_search_roles vacant runner resolver engine dns || exit 33
busy=dns
sv_search_roles vacant runner resolver engine dns && exit 34
busy=; bad=resolver
sv_search_roles scan runner resolver engine dns && exit 35
sv_search_roles vacant runner resolver engine dns && exit 36
[ "$(sv_snapshot all)" = "$(sv_serial_snapshot all)" ] || exit 37
bad=

# Reused, zombie and missing PIDs can end passive waiting. They are never
# the basis of a signal. Even late arrivals are found by the next snapshot.
(
    mkdir -p task/123
    fake_stat() {
        printf '123 (one ) two) %s 45 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 %s 21\n' "$1" "$2" > task/123/stat
    }
    fake_stat S 41
    sv_still_here runner:123:41 || exit 61
    sv_still_here runner:123:40 && exit 62
    fake_stat Z 41
    sv_still_here runner:123:41 && exit 63
    : > task/123/stat
    sv_still_here runner:123:41 || exit 64
    fake_stat S 41
    sleep() { echo "$1" >> pauses; fake_stat S 42; }
    sv_poll_stop runner:123:41 || exit 65
    [ "$(cat pauses)" = 0.1 ] || exit 66
    fake_stat S 41
    sleep() { return 1; }
    sv_poll_stop runner:123:41 && exit 67
    : > pauses
    sleep() { echo "$1" >> pauses; }
    sv_poll_stop runner:123:41 && exit 68
    [ "$(wc -l < pauses)" -eq 50 ] || exit 69
    sv_elapsed 15.01 5 && exit 70
    sv_elapsed 15.00 5 || exit 71
    sv_elapsed 14.99 5 || exit 72
    sv_signal() {
        case "$2" in
            engine:*|dns:*) [ -f sent-runner ] && [ -f sent-resolver ] || echo raced >> ordering ;;
        esac
        echo "$1 $2" > "sent-${2%%:*}"
    }
    sv_request_stop runner:123:41 resolver:456:33 engine:200:42 dns:300:55
    [ ! -e ordering ] && [ "$(cat sent-dns)" = "TERM dns:300:55" ] &&
        [ "$(cat sent-engine)" = "TERM engine:200:42" ] || exit 73
    sv_snapshot() {
        case "$(cat pass)" in
            0) echo 1 > pass; echo runner:123:40 ;;
            1) echo 2 > pass; echo engine:999:77 ;;
            2) echo 3 > pass ;;
            3) echo 4 > pass; [ "$linger" != yes ] || echo dns:999:80 ;;
        esac
    }
    sv_signal() { echo "$1 $2" >> signals; }
    sv_pid_path() { echo "$PWD/fake-$1"; }
    for pf in "$ZAPRET_PID_FILE" "$NFQWS_PID_FILE" "$DNSCRYPT_SUP_PID_FILE" "$DNSCRYPT_PID_FILE"; do echo 123 > "$pf"; done
    echo 0 > pass
    sv_drain all || exit 74
    for pf in "$ZAPRET_PID_FILE" "$NFQWS_PID_FILE" "$DNSCRYPT_SUP_PID_FILE" "$DNSCRYPT_PID_FILE"; do [ ! -e "$pf" ] || exit 87; done
    [ "$(cat pass)" = 4 ] && [ "$(cat signals)" = "$(printf 'TERM runner:123:40\nTERM engine:999:77\nKILL engine:999:77')" ] || exit 75
    echo 0 > pass; linger=yes
    echo 999 > "$DNSCRYPT_PID_FILE"
    sv_drain all 2>/dev/null && exit 76
    [ "$(cat "$DNSCRYPT_PID_FILE")" = 999 ] || exit 88
    exit 0
) || exit $?

# Publish name and PID files late, then reject a missing DNS process,
# stale receipt, or bad queue. A probe cannot bypass the full final check.
(
    zapret_core_running() { [ "$(cat sv-active)" = wanted ] && [ "$queue" = good ]; }
    dnscrypt_supervisor_is_running() { return 0; }
    dnscrypt_is_running() { [ "$dns" = up ]; }
    queue=good; dns=up
    steps=0
    sleep() {
        steps=$((steps+1))
        if [ "$steps" = 3 ]; then
            echo wanted > sv-active
            for file in "$ZAPRET_PID_FILE" "$NFQWS_PID_FILE" "$DNSCRYPT_SUP_PID_FILE" "$DNSCRYPT_PID_FILE"; do echo 123 > "$file"; done
        fi
    }
    sv_wait_stack && [ "$steps" = 3 ] || exit 77
    dns=down; steps=0
    sv_wait_stack && exit 78
    [ "$steps" = 15 ] || exit 79
    dns=up; queue=bad
    sv_probe_stack && exit 80
    queue=good; echo stale > sv-active
    sv_probe_stack && exit 81
    rm -f sv-active
    sleep() { return 1; }
    sv_wait_stack && exit 82
    exit 0
) || exit $?
(
    MODPATH="$PWD/fake"; LIST_DIR="$MODPATH/list"; DNSCRYPT_DIR="$MODPATH/dns"; CONFIG_DIR="$MODPATH/config"
    mkdir -p "$LIST_DIR" "$DNSCRYPT_DIR" "$CONFIG_DIR"
    rm() { echo "$2" >> unlinks; command rm "$@"; }
    cleanup_deprecated_layout
    [ ! -f unlinks ] || exit 89
    touch "$LIST_DIR/keep" "$LIST_DIR/custom.txt" "$LIST_DIR/a.bak"
    ln -s "$MODPATH/nothing" "$CONFIG_DIR/relax-network" || exit 90
    cleanup_deprecated_layout
    [ ! -L "$CONFIG_DIR/relax-network" ] && [ ! -e "$LIST_DIR/custom.txt" ] && [ ! -e "$LIST_DIR/a.bak" ] &&
         [ -f "$LIST_DIR/keep" ] && [ "$(wc -l < unlinks)" -eq 3 ] || exit 91
    if command -v sv_restore_saved >/dev/null; then
        STATE_DIR=$PWD
        sv_restore_saved() { echo "$1" >> restored; }
        restore_managed_sysctl first x
        touch second.state
        restore_managed_sysctl second y
        [ "$(cat restored)" = second ] || exit 92
    fi
    exit 0
) || exit $?
echo "Restart verified: ordering, PID reuse, grace, late worker, slow launch, stale receipt, DNS, queue and fallback"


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
# Synchronize a list check that completes before the connectivity wait.
# The stale local result must be discarded. Repair is allowed only after
# the network wait and the background reader have both finished.
(
    rm -f online preflight repaired
    sv_lists_unchanged() {
        if [ -f online ]; then echo twice >> preflight; return 1; fi
        echo once > preflight
        return 0
    }
    wait_for_internet() {
        wait "$sv_check"; saved_rc=$?
        (exit "$saved_rc") &
        sv_check=$!
        echo ready > connected
    }
    sv_prepare_lists() { [ -f connected ] && [ -f online ] && echo repaired > repaired; }
    sv_prepare_connected || exit 83
    [ "$(cat preflight)" = "$(printf 'once\ntwice')" ] && [ -s repaired ] || exit 84
    rm -f preflight repaired connected online
    wait_for_internet() { echo ready > connected; }
    sv_lists_unchanged() { echo finished > preflight; return 1; }
    sv_prepare_lists() { [ -s preflight ] && [ -f connected ] && [ -f online ] && echo repaired > repaired; return 1; }
    sv_prepare_connected && exit 85
    [ -s repaired ] || exit 86
) || exit $?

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
        # Exact stock slow path and both final checks stay mandatory.
        poll = stock[stock.index('    _waited=0'):stock.index('    done',stock.index('    _waited=0'))+8]
        assert poll in result[1] and 'if ! sv_wait_stack; then' in result[1]
        final = stock[stock.index('    if module_stack_is_running;',stock.index('    # Poll for readiness')):stock.index('restart_service()')]
        assert final in result[1]
        proc = (mod / 'sv-process.sh').read_text()
        (root/'handoff.sh').write_text(handoff_checks(result[0],proc))
        subprocess.run(['/bin/sh','handoff.sh'],cwd=root,check=True,timeout=8)
        final_scan = proc[proc.index('    left=$(sv_snapshot'):proc.index('    roles="resolver dns"')]
        assert final_scan + '    if [ "$kind" = all ]; then' in result[1]
        assert proc[proc.index('    roles="resolver dns"'):proc.index('stop_module_service() {')] in result[1]
        assert 'sv_signal()' not in result[1] and 'sv_role()' not in result[1]
        # A first-pass success must close both pipes before the timer wakes.
        quick = stop_checks(result[1]).replace('while sleep 1;', 'while sleep 10;')
        quick = quick.replace('for CASE in ok slow twice failed foreign tables;', 'for CASE in ok;')
        quick = quick.replace('guard-$CASE', 'quick-$CASE')
        (root / 'quick.sh').write_text(quick)
        fast = subprocess.run(['/bin/sh','quick.sh'],cwd=root,capture_output=True,check=True,timeout=4)
        assert b'no surviving child' in fast.stdout
        (root / 'guard.sh').write_text(stop_checks(result[1]))
        subprocess.run(['/bin/sh','guard.sh'],cwd=root,check=True,timeout=35)
        (root / 'checks.sh').write_text(checks(*result, 300))
        subprocess.run(['/bin/sh', 'checks.sh'], cwd=root, check=True, timeout=90)


if __name__ == '__main__':
    verify(Path(sys.argv[1]))
