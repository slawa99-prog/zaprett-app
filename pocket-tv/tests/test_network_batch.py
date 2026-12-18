"""Replay both network profiles with the v74-sv1 tester. No real strategies or sites are used."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import time
import zipfile

PROJECT = Path(__file__).resolve().parents[1]
BRIDGE = (PROJECT / 'src/main/assets/pocket_bridge.sh').read_text()
GENERATOR = BRIDGE.split('[ "$(id -u)" = 0 ] || fail')[0] + '\nprepare_network_runner "$1"\n'
ARCHIVE_HASH = 'afdcd6a48ba97d3e43192bbed3b654e3e0afded4e4cd0e586a936b382cc9a3c2'
PATCH_HASH = '3103d69c53f035be6d97a8b239bf902609ab1b8474e97d45dec2003a9707e66c'
CLI = 'system/bin/zapret'
FIXTURE = ['module.prop', 'common.sh', 'sv-process.sh', 'sv-lists.sh', 'zapret/zapret.sh',
           'dnscrypt/dnscrypt.sh', CLI]
YOUTUBE = ['https://www.youtube.com', 'https://youtu.be', 'https://i.ytimg.com',
           'https://redirector.googlevideo.com']


def prepare(archive, patch, mod):
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == ARCHIVE_HASH
    assert hashlib.sha256(patch.read_bytes()).hexdigest() in (PATCH_HASH,
        '66a0dc389fc6043a15cb07e9e7420b8e0f37848e951c889915489b0f93ff7c8f')
    with zipfile.ZipFile(archive) as z:
        for name in ['module.prop', 'common.sh', 'customize.sh', 'dnscrypt/dnscrypt.sh',
                     'service.sh', 'uninstall.sh', 'zapret/zapret.sh', CLI]:
            z.extract(name, mod)
        names = sorted(Path(n).stem for n in z.namelist() if re.fullmatch(r'zapret/[^/]+\.sh', n)
                       and n not in ['zapret/zapret.sh', 'zapret/make-unkillable.sh'])
        assert len(set(names)) == len(names) == 300
    subprocess.run(['patch', '--batch', '--forward', '--fuzz=0', '-p1', '-i', patch.resolve()],
                   cwd=mod, check=True, stdout=subprocess.DEVNULL)
    return names


def generate(mod):
    gen = mod.parent / 'gen.sh'
    assert 'case "$1" in\n    status)' not in GENERATOR and GENERATOR.count('prepare_network_runner()') == 1
    gen.write_text(GENERATOR)
    out = mod.parent / 'runner.sh'
    env = dict(os.environ, POCKET_TV_MODULE=str(mod), POCKET_TV_BASE=str(mod.parent), POCKET_TV_SHELL='/bin/sh')
    call = ['/bin/sh', gen, out]
    original = (mod / CLI).read_bytes()
    subprocess.run(call, check=True, env=env)
    result = out.read_text()
    assert original == (mod / CLI).read_bytes()
    assert 'DPI_SUITE_' not in result and '_dpi_host_idx' not in result and '_dpi_thr_idx' not in result
    assert 'sleep 2\n        if ! pid_is_running' in result and 'sv_measured=0' in result
    assert 'sv_cancel_probes "$_probe_pids" "$$"' in result
    for target in [mod / CLI, mod / 'common.sh', mod / 'sv-process.sh', mod / 'module.prop', gen]:
        data = target.read_bytes()
        if target == gen:
            changed = data.replace(b'sv_jobs_ok=1', b'sv_jobs_ok=9')
        elif target.name == 'module.prop':
            changed = data.replace(b'v74-sv1', b'v74-other').replace(b'v74-sv2', b'v74-other')
        else:
            changed = data + b'\n'
        assert data != changed
        target.write_bytes(changed)
        assert subprocess.run(call, env=env).returncode != 0, target
        target.write_bytes(data)
    subprocess.run(call, check=True, env=env)
    assert result == out.read_text()
    return result


def functions(script):
    return script[script.index('_curl_probe() {'):script.index('test_command() {')]


def batch(script):
    # Execute just the original measurements and @@RESULT emission. Omit module
    # startup/teardown, all firewall code and all configuration execution.
    start = script.index('        st_ok=0; st_err=0; st_unsup=0;')
    terminate = 'sv_net_term' if 'sv_net_term()' in script else 'sv_term_child'
    end = script.index('        ' + terminate + ' "$_nfqws_pid"', start)
    line = script.index("        printf '@@RESULT OK", end)
    code = script[start:end] + '\n'.join(script[line:].splitlines()[:2]) + '\n'
    assert 'iptables' not in code and 'sv_term_child' not in code
    return code


SIMULATE = r"""
simulate() {
    printf '%s %s\n' "$iteration" "$*" >> trace
    case "$*" in
        *'--http1.1 '*) proto=0 ;;
        *'--tlsv1.2 --tls-max 1.2 '*) proto=1 ;;
        *'--tlsv1.3 '*) proto=2 ;;
        *) return 127 ;;
    esac
    n=0
    for target in $TEST_TARGET_URLS; do
        n=$((n+1))
        case "$*" in *" $target") break;; esac
    done
    case "$MODE" in
        slow) sleep 0.20; echo 200; return ;;
        broken) return 127 ;;
    esac
    case $(((iteration + n*7 + proto*3) % 13)) in
        0) echo 'curl: (28) timeout'; return 28 ;;
        1) echo 'curl: (6) Could not resolve host'; return 6 ;;
        2) echo 'curl: (60) SSL certificate problem'; return 60 ;;
        3) echo 'curl: (4) unsupported protocol'; return 4 ;;
        4) echo 'curl: (7) refused'; return 7 ;;
        5) echo 302 ;;
        *) echo 200 ;;
    esac
}
TEST_DEBUG=0
TEST_CURL=simulate
SV_NET_WORK=$PWD
TEST_RESULT_DIR=$PWD
DPI_HOSTS=
DPI_CHECKS=
sv_net_live() { checks=$((checks+1)); [ "$MODE" != dead ] || [ "$checks" = 1 ]; }
# Only isolate kernel dependencies here. Exercise complete retry paths in test_verified.py.
sv_scope=all
sv_rules_visible() { :; }
sv_baseline() { :; }
sv_traffic() { :; }
sv_repeat_needed() { return 1; }
pid_is_running() { return 1; }
cleanup_zapret_firewall() { :; }
cleanup_test_runtime() { echo cleanup; }
"""


def replay(root, script, names, targets, mode='compare', simulator=SIMULATE):
    cfg = f'TEST_TARGET_URLS={shlex.quote(" ".join(targets))}\nSV_NET_HOSTS={len(targets)}\nMODE={mode}\n'
    test = functions(script) + cfg + simulator + '\nrun() {\niteration=0; checks=0\n' + (
        'while IFS= read -r strategy_name; do\niteration=$((iteration+1))\n' + batch(script) +
        'done < names\n}\nrun\n')
    (root / 'names').write_text(''.join(n + '\n' for n in names))
    (root / 'batch.sh').write_text(test)
    trace = root / 'trace'
    trace.write_text('')
    start = time.monotonic()
    process = subprocess.run(['/bin/sh', 'batch.sh'], text=True, capture_output=True, timeout=360, cwd=root)
    elapsed = time.monotonic() - start
    assert not process.stderr, process.stderr[:300]
    if mode == 'broken':
        assert process.returncode and 'cleanup' in process.stdout and '@@RESULT' not in process.stdout
    elif mode == 'dead':
        assert '@@RESULT SKIP 0 0 0 0 0 0 ' in process.stdout and '@@RESULT OK' not in process.stdout
    else:
        assert process.returncode == 0, process.stdout[-500:]
        raw = process.stdout.splitlines()
        assert [x.split(' ', 8)[8] for x in raw if x.startswith('@@RESULT OK ')] == names
        expected = [f'{i} -IsS -m 8 -o /dev/null -w %{{http_code}} --show-error {flag} {target}'
                    for i in range(1, len(names)+1) for target in targets
                    for flag in ['--http1.1', '--tlsv1.2 --tls-max 1.2', '--tlsv1.3']]
        actual = trace.read_text().splitlines()
        assert sorted(actual) == sorted(expected)
        assert [l.split()[0] for l in actual] == [l.split()[0] for l in expected]
    return [l for l in process.stdout.splitlines() if l.startswith('@@RESULT') or 'TLS1.2:' in l], elapsed


def test(archive, patch, fixture):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        mod = root / 'mod'
        names = prepare(archive, patch, mod)
        original = (mod / CLI).read_text()
        optimized = generate(mod)
        targets = original.split('TEST_TARGET_URLS="')[1].split('"')[0].split()
        assert len(targets) == 9 and set(YOUTUBE) <= set(targets)
        assert 'set -- ' + ' '.join(YOUTUBE) + '\n' in BRIDGE
        if fixture:
            for name in FIXTURE:
                dest = fixture / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes((mod / name).read_bytes())
        replay(root, optimized, names[:1], YOUTUBE, 'broken')
        replay(root, optimized, names[:1], YOUTUBE, 'dead')
        # Missing or partial worker data cannot be interpreted as a negative or an old success.
        bad = functions(optimized) + r"""
SV_NET_WORK=$PWD
echo 'garbage' > 1.12
sv_net_collect 1 && exit 1
printf OK@200 > 1.12
sv_net_collect 1 && exit 1
rm -f 1.12
sv_net_collect 1 && exit 1
exit 0
"""
        subprocess.run(['/bin/sh', '-c', bad], check=True, cwd=root, stderr=subprocess.DEVNULL)
        for urls in [YOUTUBE, targets]:
            for script in [original, optimized]:
                _, seconds = replay(root, script, names[:3], urls, 'slow')
                print(f'{len(urls)*3} probes, 200 ms delay, three iterations, '
                      f'{"new" if script == optimized else "old"} {seconds:.3f}s', flush=True)
            a, _ = replay(root, original, names, urls)
            b, _ = replay(root, optimized, names, urls)
            assert a == b and len(a) == 300 * (1 + len(urls))
            assert all(any(value in row for row in a) for value in ['OK', 'SSL', 'ERR', 'DNS', 'UNSUP'])
            print(f'{len(names)} entries, {len(names)*3*len(urls)} requests, all statuses and scores match', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('patch', type=Path)
    parser.add_argument('--fixture', type=Path)
    test(**vars(parser.parse_args()))
