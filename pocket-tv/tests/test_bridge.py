"""Exercise the real POSIX bridge against a fake Pocket CLI, without firewall changes."""
import os
import pathlib
import subprocess
import tempfile
import time
import unittest
import hashlib
import tarfile

BRIDGE = pathlib.Path(__file__).resolve().parents[1] / 'src/main/assets/pocket_bridge.sh'
FAKE = r'''#!/bin/sh
mod="$POCKET_TV_MODULE"
echo "$1" >> "$mod/calls"
case "$1" in
 status) cat "$mod/state"; [ "$(cat "$mod/state")" = running ] ;;
 start|restart) echo running > "$mod/state" ;;
 stop) echo stopped > "$mod/state" ;;
 strategy) IFS= read -r name; printf '%s\n' "$name" > "$mod/config/current-strategy" ;;
 test)
   MODPATH="$mod"; . "$mod/common.sh"
   downloader="$(resolve_downloader)" || { echo '! curl not found or not functional'; exit 1; }
   echo "Using curl: $downloader"
   [ "${FAKE_STUBBORN:-0}" != 1 ] || trap '' TERM
   while IFS= read -r name; do
     printf '@@TESTING %s\n' "$name"
     sleep "${FAKE_TEST_DELAY:-0.2}"
     printf '@@RESULT OK 3 4 2 4 4 4 %s\n' "$name"
   done < "$ZAPRET_TEST_STRATEGIES"
   exit "${FAKE_TEST_EXIT:-0}"
   ;;
esac
'''
COMMON = r'''resolve_downloader() {
 for candidate in "$MODPATH/curl" "$(command -v curl)"; do
  [ -x "$candidate" ] || continue
  "$candidate" --version >/dev/null 2>&1 || continue
  printf '%s\n' "$candidate"; return 0
 done
 return 1
}
'''
FAKE_PS = r'''#!/bin/sh
if [ -f "$POCKET_TV_MODULE/processes" ]; then cat "$POCKET_TV_MODULE/processes"; exit; fi
printf 'PID COMMAND\n1 init\n'
if [ "$(cat "$POCKET_TV_MODULE/state")" = running ]; then
 printf '10 /system/bin/sh %s/zapret/zapret.sh\n11 %s/nfqws\n' "$POCKET_TV_MODULE" "$POCKET_TV_MODULE"
fi
'''

class BridgeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.base = pathlib.Path(self.tmp.name)
        self.mod = self.base / 'module'
        for directory in ['system/bin', 'config', 'strategy']:
            (self.mod / directory).mkdir(parents=True)
        (self.mod / 'module.prop').write_text('id=zapret\nauthor=sevcator\nversion=v71\nversionCode=71\n')
        (self.mod / 'system/bin/zapret').write_text(FAKE)
        (self.mod / 'common.sh').write_text(COMMON)
        native = self.base / 'curl-native'
        native.write_text('#!/bin/sh\necho "curl 8.22.0 Android OpenSSL/3.5.8"\necho "Protocols: http https"\n')
        native.chmod(0o700)
        certificates = self.base / 'ca.pem'
        certificates.write_text('test certificate fixture\n')
        (self.mod / 'state').write_text('running\n')
        (self.mod / 'config/current-strategy').write_text('general\n')
        self.names = ['general', "name's special $thing"]
        for name in self.names:
            (self.mod / 'strategy' / (name + '.sh')).write_text('# strategy\n')
        self.bin = self.base / 'tools'; self.bin.mkdir()
        (self.bin / 'ps').write_text(FAKE_PS); (self.bin / 'ps').chmod(0o700)
        self.env = dict(os.environ, POCKET_TV_STAGING=str(self.base / 'staging'), POCKET_TV_MODULE=str(self.mod), POCKET_TV_BASE=str(self.base / 'data'), POCKET_TV_SHELL='/bin/sh', POCKET_TV_CURL_SOURCE=str(native), POCKET_TV_CA_SOURCE=str(certificates))
        self.env['PATH'] = str(self.bin) + os.pathsep + self.env['PATH']

    def tearDown(self):
        # A failed assertion must not leak the detached runner.
        self.call('cancel-test', check=False)
        try: self.done(timeout=20)
        except AssertionError: pass
        self.tmp.cleanup()

    def call(self, *args, check=True):
        return subprocess.run(['/bin/sh', str(BRIDGE), *args], env=self.env, capture_output=True, text=True, timeout=15, check=check)

    def done(self, timeout=12):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            out = self.call('poll').stdout
            if any('@@STATE ' + state in out for state in ['completed', 'cancelled', 'failed', 'interrupted', 'idle']):
                return out
            time.sleep(.15)
        raise AssertionError(self.call('log').stdout)

    def test_video_trials_do_not_change_boot_choice_and_only_commit_a_verified_target(self):
        meta = self.call('inspect').stdout
        digest = next(l.split(' ',1)[1] for l in meta.splitlines() if l.startswith('@@CATALOG_ID '))
        session=self.base/'data/session'; session.mkdir(parents=True)
        for key,val in dict(id='trial-1',state='completed',profile='youtube',**{'catalog-id':digest}).items():
            (session/key).write_text(val+'\n')
        original='general'; other=self.names[1]
        cli=self.mod/'system/bin/zapret'
        cli.write_text(FAKE.replace("strategy) IFS=", "strategy) printf 'Select strategy name: ' >&2; IFS=")
            .replace("start|restart) echo", "start|restart) printf 'module status: ' >&2; echo"))
        def switch(act,goal=other,cat=digest):
            # Match the APK's su transport, where stderr and stdout share one pipe.
            return subprocess.check_output(['/bin/sh', str(BRIDGE), 'video-transition',act,'trial-1',cat,original,goal],
                env=self.env, stderr=subprocess.STDOUT, text=True)
        self.assertEqual(['@@VIDEO ready'],switch('try').splitlines())
        timed = self.call('video-transition','try','trial-1',digest,original,other,'ranked','timings').stdout
        self.assertRegex(timed, r'(?m)^@@VIDEO_TIMES(?: [0-9.]+){5}$')
        self.assertEqual(['@@VIDEO ready'],[line for line in timed.splitlines() if line.startswith('@@VIDEO ')])
        self.assertEqual(original,(self.mod/'config/current-strategy').read_text().strip())
        self.assertIn('@@VIDEO changed',switch('commit',cat='old'))
        self.assertIn('@@VIDEO restored',switch('restore-off'))
        self.assertEqual('stopped',(self.mod/'state').read_text().strip())
        self.assertIn('@@VIDEO ready',switch('try'))
        self.assertEqual(['@@VIDEO committed'],switch('commit').splitlines())
        self.assertEqual(other,(self.mod/'config/current-strategy').read_text().strip())
        self.assertEqual('running',(self.mod/'state').read_text().strip())
        self.assertIn('@@VIDEO changed',switch('try',original))

    def trial_fixture(self):
        # Pin the fixture only in a temporary copy. Production pins remain strict.
        (self.mod/'module.prop').write_text('id=zapret\nauthor=sevcator\nversion=v74-sv1\nversionCode=74\n')
        (self.mod/'strategy/ALT.sh').write_text('# test\n')
        cli=self.mod/'system/bin/zapret'
        cli.write_text(FAKE.replace('start|restart) echo', """start|restart)
   cat "$mod/config/current-strategy" > "$mod/trial-name"
   case "$INJECT" in
     fail) exit 7;;
     external) echo other > "$mod/config/current-strategy";;
     replaced) echo ALT > "$mod/alternate" && mv -f "$mod/alternate" "$mod/config/current-strategy";;
   esac
   echo"""))
        script=self.base/'pinned.sh'
        text=BRIDGE.read_text()
        for key,path in [('stock_common',self.mod/'common.sh'), ('trial_cli',cli)]:
            old=next(line for line in text.splitlines() if line.startswith(key+'='))
            text=text.replace(old,key+'='+hashlib.sha256(path.read_bytes()).hexdigest())
        script.write_text(text)
        digest=next(l.split(' ',1)[1] for l in self.call('inspect').stdout.splitlines() if l.startswith('@@CATALOG_ID '))
        def trial(action='try', injection='', target='ALT'):
            (self.mod/'calls').write_text('')
            return subprocess.run(['/bin/sh',str(script),'video-transition',action,'',digest,'general',target,'direct','timings'],
                env=dict(self.env, INJECT=injection),capture_output=True,timeout=12,text=True)
        return trial

    def test_temporary_choice_skips_two_menus_and_restores_exact_saved_bytes(self):
        trial=self.trial_fixture()
        choice=self.mod/'config/current-strategy'
        choice.write_bytes(b'general')
        choice.chmod(0o640)
        for fail,status in [('', 'ready'), ('fail', 'no_service')]:
            result=trial(injection=fail)
            self.assertEqual(0,result.returncode,result.stderr)
            self.assertIn('@@VIDEO_SELECTOR atomic', result.stdout)
            self.assertIn('@@VIDEO '+status, result.stdout)
            self.assertEqual(['restart'], (self.mod/'calls').read_text().splitlines())
            self.assertEqual('ALT\n',(self.mod/'trial-name').read_text())
            self.assertEqual(b'general',choice.read_bytes())
            self.assertEqual(0o640,choice.stat().st_mode & 0o777)
            self.assertEqual([choice],list(choice.parent.iterdir()))
        self.assertIn('@@VIDEO_SELECTOR unchanged', trial(target='general').stdout)
        self.assertIn('@@VIDEO committed',trial('commit').stdout)
        self.assertEqual(['strategy','restart'],(self.mod/'calls').read_text().splitlines())
        self.assertEqual('ALT\n',choice.read_text())

    def test_interrupted_shutdown_rolls_back_without_scoring_or_committing(self):
        trial=self.trial_fixture()
        script=self.base/'pinned.sh'
        # Stub the generator and the module, keeping the real trial lock,
        # temporary choice, status protocol, exit handling and rollback.
        script.write_text(script.read_text().replace('video_trial_start() (', """
prepare_restart_runner() (
    cat > "$1" <<'STALLED'
mkdir "$SV_RESTART_DIR/first"
echo processes > "$SV_RESTART_DIR/first/phase"
touch "$SV_RESTART_DIR/stopping" "$SV_RESTART_DIR/first/expired"
exit 1
STALLED
)
video_trial_start() ("""))
        choice=self.mod/'config/current-strategy'
        choice.write_bytes(b'general')
        for action in ('try','commit'):
            res=trial(action)
            self.assertEqual(76,res.returncode,res.stderr)
            self.assertIn('@@VIDEO_STOP_FAILURE first processes deadline',res.stdout)
            self.assertNotIn('@@VIDEO ',res.stdout)
            self.assertFalse((self.base/'data/action.lock').exists())
            if action=='try':
                self.assertEqual(b'general',choice.read_bytes())
            else:
                self.assertEqual('ALT',choice.read_text().strip())
        # A fresh recovery cannot commit the interrupted target.
        self.assertIn('@@VIDEO restored',self.trial_fixture()('restore-on').stdout)
        self.assertEqual('general',choice.read_text().strip())

    def test_trial_never_restores_over_an_external_change(self):
        trial=self.trial_fixture()
        choice=self.mod/'config/current-strategy'
        for modification,expected in [('external','other'),('replaced','ALT')]:
            choice.write_text('general\n')
            result=trial(injection=modification)
            self.assertNotEqual(0,result.returncode)
            self.assertNotIn('@@VIDEO ready',result.stdout)
            self.assertEqual(expected,choice.read_text().strip())
            self.assertEqual([choice],list(choice.parent.iterdir()))

    def test_unknown_module_and_unavailable_staging_use_the_normal_menu(self):
        trial=self.trial_fixture()
        for path in [self.mod/'system/bin/zapret',self.mod/'common.sh']:
            original=path.read_bytes()
            path.write_bytes(original+b'\n')
            self.assertIn('@@VIDEO_SELECTOR menu',trial().stdout)
            self.assertEqual(['strategy','restart','strategy'],(self.mod/'calls').read_text().splitlines())
            path.write_bytes(original)
        (self.bin/'cp').write_text('#!/bin/sh\nexit 1\n')
        (self.bin/'cp').chmod(0o700)
        self.assertIn('@@VIDEO_SELECTOR menu',trial().stdout)
        self.assertEqual('general\n',(self.mod/'config/current-strategy').read_text())
        self.assertEqual(['current-strategy'],os.listdir(self.mod/'config'))

    def test_video_recovery_waits_only_for_its_own_operation(self):
        digest = next(l.split(' ',1)[1] for l in self.call('inspect').stdout.splitlines() if l.startswith('@@CATALOG_ID '))
        args = ['',digest,'general',self.names[1],'direct','timings']
        lock = self.base/'data/action.lock'
        # Only the first command stalls. The app can lose its response while
        # the worker is still alive and still owns the original service.
        (self.mod/'system/bin/zapret').write_text(FAKE.replace('start|restart) echo', r"""
 start|restart)
   if [ ! -f "$mod/stalled" ]; then
     for i in 1 2 3 4 5; do echo "$i"; done > "$POCKET_TV_BASE/action.lock/video-clock"
     touch "$mod/stalled"
     sleep 3
   fi
   echo"""))
        with subprocess.Popen(['/bin/sh',str(BRIDGE),'video-transition','try',*args],
                              env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as worker:
            until = time.monotonic()+5
            while not (self.mod/'stalled').is_file() and time.monotonic()<until:
                time.sleep(0.02)
            self.assertTrue((self.mod/'stalled').is_file())
            owner = (lock/'owner').read_text()
            for foreign in (['other',*args[1:]],args[:3]+['general',*args[4:]],args[:-2]+['ranked','timings']):
                refused = self.call('video-transition','restore-on',*foreign,check=False)
                self.assertEqual(75,refused.returncode)
                self.assertNotIn('@@VIDEO_WAIT ',refused.stdout)
                self.assertEqual(owner, (lock/'owner').read_text())
            restored = self.call('video-transition','restore-on',*args)
            out,err = worker.communicate(timeout=5)
            self.assertEqual(0,worker.returncode,err)
            self.assertIn('@@VIDEO ready',out)
        self.assertIn('@@VIDEO_WAIT readiness',restored.stdout)
        self.assertRegex(restored.stdout,r'@@VIDEO_WAIT_SECONDS [1-9]')
        self.assertIn('@@VIDEO restored',restored.stdout)
        self.assertEqual('general',(self.mod/'config/current-strategy').read_text().strip())
        self.assertEqual(2,(self.mod/'calls').read_text().splitlines().count('restart'))
        self.assertFalse(lock.exists())

    def test_recovery_wait_is_bounded_and_rechecks_state(self):
        digest = next(l.split(' ',1)[1] for l in self.call('inspect').stdout.splitlines() if l.startswith('@@CATALOG_ID '))
        args = ['',digest,'general',self.names[1],'direct']
        lock = self.base/'data/action.lock'
        lock.mkdir(parents=True)
        owner = lock/'owner'
        token = pathlib.Path('/proc/self/stat').read_text().rsplit(')',1)[1].split()[19]
        owner.write_text(f"{os.getpid()} {token} {pathlib.Path('/proc/sys/kernel/random/boot_id').read_text()}")
        (lock/'video-key').write_text('\n'.join(args)+'\n')
        # Accelerate sleep on the test stand only. A live worker keeps ownership.
        sleep = self.bin/'sleep'
        sleep.write_text('#!/bin/sh\necho tick >> "$POCKET_TV_BASE/ticks"\n')
        sleep.chmod(0o700)
        try:
            busy = self.call('video-transition','restore-off',*args,'timings',check=False)
            self.assertEqual(75,busy.returncode)
            self.assertIn('@@VIDEO_WAIT_SECONDS 30',busy.stdout)
            self.assertEqual(30,len((self.base/'data/ticks').read_text().splitlines()))
            self.assertTrue(owner.is_file())
            # A user change during the wait must survive the old rollback.
            sleep.write_text('#!/bin/sh\necho external > "$POCKET_TV_MODULE/config/current-strategy"\n'
                             'mv "$POCKET_TV_BASE/action.lock" "$POCKET_TV_BASE/finished"\n')
            res = self.call('video-transition','restore-off',*args,'timings')
            self.assertIn('@@VIDEO changed',res.stdout)
            self.assertEqual('external',(self.mod/'config/current-strategy').read_text().strip())
            self.assertEqual('running',(self.mod/'state').read_text().strip())
        finally:
            sleep.unlink()
            if owner.exists(): owner.unlink()

    def test_manual_video_without_history_and_after_interruption(self):
        digest = next(l.split(' ',1)[1] for l in self.call('inspect').stdout.splitlines() if l.startswith('@@CATALOG_ID '))
        session = self.base/'data/session'
        def step(action, sid, mode='direct', cat=digest):
            return self.call('video-transition', action, sid, cat, 'general', self.names[1], mode).stdout.strip()
        self.assertEqual('@@VIDEO changed', step('try', '', 'ranked'))
        self.assertEqual('@@VIDEO ready', step('try', ''))
        self.assertEqual('@@VIDEO restored', step('restore-on', ''))
        self.assertFalse((session/'id').exists())
        session.mkdir(parents=True, exist_ok=True)
        for key,val in {'id':'old','state':'running','profile':'youtube','catalog-id':digest}.items():
            (session/key).write_text(val+'\n')
        self.assertIn('@@STATE interrupted', self.call('poll').stdout)
        self.assertEqual('@@VIDEO changed', step('try', 'old', 'ranked'))
        self.assertEqual('@@VIDEO changed', step('try', ''))
        self.assertEqual('@@VIDEO changed', step('try', 'old', cat='foreign'))
        self.assertEqual('@@VIDEO ready', step('try', 'old'))
        self.assertEqual('general', (self.mod/'config/current-strategy').read_text().strip())
        self.assertEqual('@@VIDEO restored', step('restore-off', 'old'))
        self.assertEqual('stopped', (self.mod/'state').read_text().strip())
        self.assertEqual('running', (session/'state').read_text().strip())
        (session/'id').write_text('new\n')
        self.assertEqual('@@VIDEO changed', step('commit', 'old'))

    def test_rollbacks_cannot_steal_a_live_lock_or_erase_completed_network_results(self):
        names = ['2025_01_06', '2alt2', '2alt3', '2alt4'] + [f'ALT{i}' for i in range(5, 301)]
        for old in (self.mod/'strategy').glob('*.sh'):
            old.unlink()
        for name in names:
            (self.mod/'strategy'/(name+'.sh')).write_text('# test fixture\n')
        (self.mod/'module.prop').write_text('id=zapret\nauthor=sevcator\nversion=v74-sv2\nversionCode=74\n')
        selected = self.mod/'config/current-strategy'
        selected.write_text('2alt4\n')
        digest = next(l.split(' ',1)[1] for l in self.call('inspect').stdout.splitlines() if l.startswith('@@CATALOG_ID '))
        session = self.base/'data/session'
        session.mkdir(parents=True, exist_ok=True)
        for key,value in {'id':'qa300','state':'completed','profile':'youtube','total':'300','catalog-id':digest}.items():
            (session/key).write_text(value+'\n')
        (session/'test.log').write_text(''.join(f'@@RESULT OK 4 4 4 4 4 4 {name}\n' for name in names))
        report = self.call('poll').stdout
        self.assertEqual(300, report.partition('@@LOGTAIL')[0].count('@@RESULT '))
        lock = session.parent/'action.lock'
        lock.mkdir()
        token = pathlib.Path('/proc/self/stat').read_text().rsplit(') ',1)[1].split()[19]
        boot = pathlib.Path('/proc/sys/kernel/random/boot_id').read_text().strip()
        owner = f'{os.getpid()} {token} {boot}\n'
        (lock/'owner').write_text(owner)
        def trial(action,original,target,catalog=digest):
            return self.call('video-transition',action,'qa300',catalog,original,target,'direct',check=False)
        for result in (trial('restore-on',names[0],'2alt4','old'), trial('restore-on',names[0],'2alt4'),
                       trial('try','2alt4','2alt2')):
            self.assertEqual(75,result.returncode)
            self.assertIn('Предыдущая операция',result.stderr)
        self.assertEqual(owner,(lock/'owner').read_text())
        self.assertEqual('2alt4',selected.read_text().strip())
        self.assertEqual(report,self.call('poll').stdout)
        # Reboot with a recycled PID. Refuse an obsolete restore but accept a
        # fresh direct trial bound to the current catalog and network receipt.
        (lock/'owner').write_text(f'{os.getpid()} {token} previous-boot\n')
        self.assertIn('@@VIDEO changed',trial('restore-on',names[0],'2alt4','old').stdout)
        self.assertEqual('2alt4',selected.read_text().strip())
        self.assertIn('@@VIDEO ready',trial('try','2alt4','2alt2').stdout)
        self.assertIn('@@VIDEO restored',trial('restore-on','2alt4','2alt2').stdout)
        self.assertEqual('2alt4',selected.read_text().strip())
        self.assertEqual(report,self.call('poll').stdout)
        self.assertNotIn('test',(self.mod/'calls').read_text().splitlines())

    def test_video_needs_results_from_the_current_version_and_edition(self):
        prop = self.mod / 'module.prop'
        def edition(code,label):
            prop.write_text(f'id=zapret\nauthor=sevcator\nversion={label}\nversionCode={code}\n')
            return next(l.split()[1] for l in self.call('inspect').stdout.splitlines() if l.startswith('@@CATALOG_ID '))
        old_stock,old_sv,stock,sv,sv2 = (edition(code,label) for code,label in
            ((73,'v73'),(73,'v73-sv1'),(74,'v74'),(74,'v74-sv1'),(74,'v74-sv2')))
        self.assertEqual(5, len({old_stock,old_sv,stock,sv,sv2}))
        mode=self.mod/'config/interface-only'
        mode.write_text("wlan0")
        self.assertNotEqual(sv2,edition(74,'v74-sv2'))
        mode.unlink()
        self.assertEqual(sv,edition(74,'v74-sv1'))
        session = self.base / 'data/session'
        session.mkdir(parents=True)
        for key,val in {'id':'old','state':'completed','profile':'youtube'}.items():
            (session/key).write_text(val+'\n')
        target = self.names[1]
        for stale in (old_stock,old_sv,stock,sv2):
            (session/'catalog-id').write_text(stale+'\n')
            self.assertEqual('@@VIDEO changed', self.call('video-transition','try','old',stale,'general',target).stdout.strip())
            self.assertFalse((self.mod/'calls').exists())
        (session/'catalog-id').write_text(sv+'\n')
        self.assertEqual('@@VIDEO ready', self.call('video-transition','try','old',sv,'general',target).stdout.strip())
        self.assertEqual('general', (self.mod/'config/current-strategy').read_text().strip())
        future=edition(75,'v75')
        (session/'catalog-id').write_text(future+'\n')
        self.assertEqual('@@VIDEO changed', self.call('video-transition','try','old',future,'general',target).stdout.strip())

    def tv_fixture(self):
        # Use the same feature checks with an isolated module and a test-only
        # hash. Never touch the device, a real CLI or the host's network.
        script = self.base/'tv-bridge.sh'
        content=BRIDGE.read_text()
        anchor=next(line for line in content.splitlines() if line.startswith('stock_common='))
        script.write_text(content.replace(anchor,'stock_common='+hashlib.sha256(COMMON.encode()).hexdigest()))
        (self.mod/'module.prop').write_text('id=zapret\nauthor=sevcator\nversion=v74-sv1\nversionCode=74\n')
        (self.mod/'zapret').mkdir()
        (self.mod/'zapret/zapret.sh').write_text('apply_quic_block\n')
        (self.mod/'strategy/2alt4.sh').write_text('# stub')
        (self.mod/'config/current-strategy').write_text('2alt4\n')
        for tool,body in {
            'am':'test "$1" = get-current-user && echo "${TEST_USER:-0}"',
            'cmd':'test "$*" = "package list packages -U" || exit 1\necho "package:com.google.android.youtube.tv uid:10341"\necho "package:other uid:${TEST_OTHER:-10423}"',
            'iptables':r'''echo "$*" >> "$POCKET_TV_MODULE/checked"
[ "$TEST_FAIL" != 1 ] || exit 1
case "$*" in
"-t filter -C OUTPUT -j ZAPRET_QUIC") exit 0 ;;
"-t filter -v -S ZAPRET_QUIC")
 echo "[12:1200] -A ZAPRET_QUIC -p udp --dport 443 -m owner --uid-owner 10341 -j REJECT"
 echo "[91:9100] -A ZAPRET_QUIC -p udp --dport 443 -m owner --uid-owner 10342 -j REJECT";;
"-t filter -C ZAPRET_QUIC -p udp --dport 443 -m owner --uid-owner 10341 -j REJECT --reject-with icmp"*) exit 0 ;;
*) exit 1 ;;
esac''',
            'ip6tables':'exec iptables "$@"',
        }.items():
            f=self.bin/tool; f.write_text('#!/bin/sh\n'+body+'\n'); f.chmod(0o700)
        def run(action,expected=True,choice='2alt4',extra=(),**env):
            result=subprocess.run(['/bin/sh',str(script),action,choice,*extra],capture_output=True,timeout=12,
                text=True,env={**self.env,**env})
            self.assertEqual(expected, result.returncode==0,(action, result.stdout, result.stderr))
            return result.stdout
        return run,self.mod/'config/quic-block'

    def test_tv_evidence_is_scoped_summary_only(self):
        run,setting=self.tv_fixture()
        run('tv-tcp-on')
        self.assertIn('youtube.tv',setting.read_text())
        fake=self.bin/'logcat'
        fake.write_text(r"""#!/bin/sh
echo "$*" >>"$POCKET_TV_MODULE/logcmd"
case "$*" in "-b main -d --uid=10341 -v epoch -T "*".*"*) exit 12;; "-b main -d --uid=10341 -v epoch -T "*) ;; *) exit 11;; esac
# Keep mock log lines inside the trial even when UID resolution crosses a second.
now=$(($(echo "$8" | cut -d. -f1)+1))
echo "$((now-20)).000 E MediaCodec configure failed private-old"
echo "$now.000 E ERR_NAME_NOT_RESOLVED https://rr3.googlevideo.com/videoplayback?token=private"
echo "$now.001 E sockettimeoutexception uid=10341 private"
echo "$now.002 E response code: 403"
echo "$now.003 E HTTP/2 429"
echo "$now.004 E HTTP status 502"
echo "$now.005 E SSLHandshakeException"
echo "$now.006 E ERR_CONNECTION_RESET"
echo "$now.007 E ERR_QUIC_PROTOCOL_ERROR"
echo "$now.008 E NoRouteToHostException"
echo "$now.009 E DRMsessionexception"
echo "$now.010 E HTTP/2 4031"
echo "$now.011 W MediaCodec: failed to set dataspace on surface (private)"
echo "$now.012 D MediaCodec: Allocating component failed, try next one. private"
echo "$now.013 I MediaCodec: release failed private"
i=0
while [ "$i" -lt 40 ]; do
  echo "$now.014 W MediaCodec: failed to query optional parameter private"
  i=$((i+1))
done
echo "$now.015 D CCodec: Created component [c2.android.avc.decoder]"
echo "$now.015 D CCodec: Created component [c2.android.opus.decoder]"
echo "$now.015 D MediaCodecList: Found c2.android.av1.decoder"
echo "$now.015 D CCodec: Created component [c2.android.av1.encoder]"
if [ "$HARD" = 1 ]; then
  echo "$now.015 E MediaCodec: configure failed with err 0x80001000 video/av01"
  echo "$now.016 E MediaCodec: start failed private audio/opus"
  echo "$now.017 E MediaCodecVideoDecoderException VP9"
  echo "$now.018 E decoderinitializationexception aac"
  echo "$now.019 E MediaCodec: Codec reported err 0xfffffff4 video/avc"
  echo "$now.020 E AudioTrack: ERROR initializing"
fi
exit "$EXIT_CODE"
""")
        fake.chmod(0o700)
        start=str(int(time.time()*1000)-1500)
        out=run('tv-evidence',choice=start,EXIT_CODE='0')
        self.assertIn('@@TV_LOG read',out)
        self.assertIn('@@TV_RULE ok',out)
        self.assertIn('@@TV_UDP 12/12',out)
        for key in ('DNS','VIDEO_HOST','TIMEOUT','HTTP403','HTTP429','HTTP5XX','TLS','RESET','QUIC','ROUTE','DRM'):
            self.assertIn('@@TV_SIGNAL '+key+' 1',out.splitlines())
        for fragment in ('DECODE','private','https','10341','googlevideo'):
            self.assertNotIn(fragment,out)
        for key in ('MC_SURFACE','MC_RETRY','MC_RELEASE'):
            self.assertIn('@@TV_SIGNAL '+key+' 1',out.splitlines())
        self.assertIn('@@TV_SIGNAL MC_OTHER 40',out.splitlines())
        self.assertIn('@@TV_SIGNAL OPENED_AVC 1',out.splitlines())
        self.assertIn('@@TV_SIGNAL OPENED_OPUS 1',out.splitlines())
        self.assertNotIn('OPENED_AV1',out)
        explicit=run('tv-evidence',choice=start,EXIT_CODE='0',HARD='1')
        for label in ('DECODE 5','MC_INIT 1','MC_CONFIG 1','MC_START 1','MC_CODEC 2','MC_RESOURCE 2',
                      'MC_AUDIO 2','MC_VIDEO 3','AVC 1','AV1 1','VP9 1','OPUS 1','AAC 1','AUDIO_OUT 1'):
            self.assertIn('@@TV_SIGNAL '+label,explicit.splitlines())
        for forbidden in ('private','0x80001000','0xfffffff4','https','10341'):
            self.assertNotIn(forbidden,explicit)
        self.assertIn('-T '+start[:10]+'.'+start[10:],(self.mod/'logcmd').read_text())
        failed=run('tv-evidence',choice=start,EXIT_CODE='1')
        self.assertNotIn('@@TV_SIGNAL',failed)
        self.assertIn('@@TV_LOG unavailable',failed)
        for bad in ('1','123456789012a',str(int(time.time()*1000)-310000)):
            run('tv-evidence',False,choice=bad)
        for bad in ({'TEST_OTHER':'10341'},{'TEST_USER':'10'}):
            self.assertIn('@@TV_LOG unavailable',run('tv-evidence',choice=start,**bad))
        self.assertEqual(3,len((self.mod/'logcmd').read_text().splitlines()))
        self.assertEqual(['restart'],(self.mod/'calls').read_text().splitlines())

    def test_tv_catalog_grouping_is_data_only_and_apply_checks_preconditions(self):
        run,setting=self.tv_fixture()
        for name,group in [('2alt4','aaa'),("name's special $thing",'aaa'),('general','bbb')]:
            (self.mod/'strategy'/(name+'.sh')).write_text(
                'touch "$POCKET_TV_MODULE/forbidden"\n# --filter-tcp=443 /list-google.txt '+name+'\n'
                'config="$config --filter-tcp=443 --hostlist=$MODPATH/list/list-google.txt --option='+group+' --new"\n')
        rows=run('tv-evidence',choice=str(int(time.time()*1000))).splitlines()
        ids={line.split(' ',2)[2]:line.split(' ',2)[1] for line in rows if line.startswith('@@PROFILE ')}
        self.assertIn('@@PROFILE_END ok',rows)
        self.assertEqual(ids['2alt4'],ids[self.names[1]])
        self.assertNotEqual(ids['2alt4'],ids['general'])
        self.assertFalse((self.mod/'forbidden').exists())
        catalog=next(x.split()[1] for x in run('inspect').splitlines() if x.startswith('@@CATALOG_ID '))
        for extra in [('general','off',catalog),('2alt4','on',catalog),('2alt4','off','old')]:
            run('tv-apply',False,'general',extra=extra)
        self.assertFalse((self.mod/'calls').exists())
        self.assertIn('@@APPLIED general',run('tv-apply',True,'general',extra=('2alt4','off',catalog)))
        self.assertEqual(['strategy','restart'],(self.mod/'calls').read_text().splitlines())
        self.assertEqual('general\n',(self.mod/'config/current-strategy').read_text())
        self.assertFalse(setting.exists())

    def test_explicit_tv_transport_is_scoped_verified_and_reversible(self):
        run,setting=self.tv_fixture()
        for original in (None,b'off\n',b'0'):
            if original is not None: setting.write_bytes(original)
            self.assertIn('@@TV_TCP off',run('inspect'))
            self.assertIn('@@TV_TCP on',run('tv-tcp-on'))
            self.assertEqual(b'com.google.android.youtube.tv\n',setting.read_bytes())
            self.assertIn('@@TV_TCP on',run('inspect'))
            self.assertIn('--uid-owner 10341',(self.mod/'checked').read_text())
            self.assertIn('@@TV_TCP off',run('tv-tcp-off'))
            self.assertEqual(original,setting.read_bytes() if setting.exists() else None)
        self.assertEqual(['restart']*6,(self.mod/'calls').read_text().splitlines())
        self.assertEqual('2alt4\n',(self.mod/'config/current-strategy').read_text())

    def test_tv_transport_rejects_conflicts_and_preserves_external_settings(self):
        run,setting=self.tv_fixture()
        for external in ('global','1','other.app','com.google.android.youtube.tv'):
            setting.write_text(external)
            self.assertIn('@@TV_TCP external',run('inspect'))
            run('tv-tcp-on',False);run('tv-tcp-off',False)
            self.assertEqual(external,setting.read_text())
        setting.unlink()
        run('tv-tcp-on',False,TEST_USER='10')
        run('tv-tcp-on',False,TEST_OTHER='10341')
        run('tv-tcp-on',False,choice='general')
        self.assertFalse(setting.exists())
        self.assertFalse((self.mod/'calls').exists())
        run('tv-tcp-on')
        setting.write_text('other.app')
        run('tv-tcp-off',False)
        self.assertEqual('other.app',setting.read_text())

    def test_tv_transport_rolls_back_if_service_did_not_install_rule(self):
        run,setting=self.tv_fixture()
        setting.write_bytes(b'off\n')
        run('tv-tcp-on',False,TEST_FAIL='1')
        self.assertEqual(b'off\n',setting.read_bytes())
        self.assertEqual(['restart','restart'],(self.mod/'calls').read_text().splitlines())
        self.assertIn('@@TV_TCP off',run('inspect'))
        self.assertIn('@@SERVICE running',run('inspect'))

    def test_same_choice_restarts_directly_and_stale_receipt_is_not_live(self):
        # A sleeping Python child provides a real /proc start time.
        import sys
        (self.mod/'strategy/2alt4.sh').write_text('# stub')
        current=self.mod/'config/current-strategy'
        current.write_text('2alt4\n')
        directory=self.mod/'.service'
        directory.mkdir()
        (self.mod/'zapret').mkdir()
        binary=self.mod/'zapret/nfqws'
        binary.symlink_to(sys.executable)
        cli=self.mod/'system/bin/zapret'
        cli.write_text(FAKE.replace('start|restart) echo running',
            'start|restart) if [ -p /proc/$$/fd/1 ]; then echo DIRECT; fi; echo running'))
        worker=subprocess.Popen([sys.executable,'-c','import time; time.sleep(35)'])
        try:
            p=worker.pid
            tick=pathlib.Path('/proc/'+str(p)+'/stat').read_text().split(') ')[1].split()[19]
            (directory/'zapret.pid').write_text(str(os.getpid()))
            (directory/'nfqws.pid').write_text(str(p))
            marker=directory/'sv-active'
            marker.write_text(f'{p}\n{tick}\n2alt4\n')
            self.assertIn('@@SERVICE running', self.call('inspect').stdout)
            self.assertIn('DIRECT',self.call('apply','2alt4').stdout)
            self.assertIn('DIRECT',self.call('reapply','2alt4').stdout)
            self.assertEqual(['restart','restart'],(self.mod/'calls').read_text().splitlines())
            self.assertNotEqual(0,self.call('reapply','general',check=False).returncode)
            self.assertEqual('2alt4',current.read_text().strip())
            marker.write_text(f'{p}\n{tick}\nALT13\n')
            self.assertIn('@@SERVICE degraded', self.call('inspect').stdout)
            self.assertNotEqual(0,self.call('apply','2alt4',check=False).returncode)
            marker.write_text(f'{p}\n0\n2alt4\n')
            self.assertIn('@@SERVICE degraded', self.call('inspect').stdout)
        finally:
            worker.terminate()
            worker.wait()

    def test_catalog_selects_literal_name_and_restarts(self):
        out = self.call('inspect').stdout
        self.assertIn('@@COMPATIBLE 1', out)
        self.assertIn('@@STRATEGY ' + self.names[1], out)
        self.call('apply', self.names[1])
        self.assertEqual(self.names[1], (self.mod / 'config/current-strategy').read_text().strip())
        self.assertEqual('restart', (self.mod / 'calls').read_text().splitlines()[-1])
        self.assertNotEqual(0, self.call('apply', '../general', check=False).returncode)

    def test_reconnecting_saved_strategy_while_stopped_only_starts(self):
        (self.mod/'state').write_text('stopped\n')
        self.call('apply', 'general')
        self.assertEqual(['start'], (self.mod/'calls').read_text().splitlines())
        self.call('apply', 'general')  # Explicit retry while running still repairs it.
        self.assertEqual(['start','restart'], (self.mod/'calls').read_text().splitlines())

    def test_manual_choice_rolls_back_even_when_start_lies(self):
        for state, rc in [('running', 7), ('running', 0), ('stopped', 0)]:
            (self.mod/'state').write_text(state+'\n')
            cli = self.mod/'system/bin/zapret'
            cli.write_text(FAKE.replace('start|restart) echo running',
                'start|restart) if [ "$(cat "$mod/config/current-strategy")" != general ]; then echo stopped > "$mod/state"; exit %s; fi; echo running' % rc))
            self.assertNotEqual(0, self.call('apply', self.names[1], check=False).returncode)
            self.assertEqual('general', (self.mod/'config/current-strategy').read_text().strip())
            self.assertEqual(state, (self.mod/'state').read_text().strip())

    def test_service_state_is_verified_before_and_after_testing(self):
        cli = self.mod/'system/bin/zapret'
        cli.write_text(FAKE.replace('stop) echo stopped', 'stop) exit 0; echo stopped'))
        self.call('launch-test','youtube','refused-stop')
        self.assertIn('@@STATE failed',self.done())
        self.assertNotIn('test', (self.mod/'calls').read_text().splitlines())
        cli.write_text(FAKE.replace('start|restart) echo running', 'start|restart) exit 0; echo running'))
        self.call('launch-test','youtube','refused-restore')
        out = self.done()
        self.assertIn('@@STATE failed',out)
        self.assertIn('@@RESTORE failed',out)
        self.assertIn('@@RESULT OK',out)

    def test_partial_or_duplicate_results_cannot_complete(self):
        for replacement in ['     break\n   done <','     printf "@@RESULT SKIP 0 0 0 0 0 0 %s\\n" "$name"\n   done <']:
            cli = self.mod/'system/bin/zapret'
            cli.write_text(FAKE.replace('   done <',replacement))
            self.call('launch-test','youtube','truncated')
            out = self.done()
            self.assertIn('@@STATE failed',out)
            self.assertIn('@@RESULT OK',out)
            self.assertIn('Неполные',out)

    def test_native_start_and_external_tester_do_not_race_changes(self):
        for cmd in [f'/system/bin/sh {self.mod}/system/bin/zapret start',
                    f'/system/bin/sh {self.mod}/system/bin/zapret test',
                    f'/data/adb/magisk/busybox ash {self.mod}/service.sh']:
            (self.mod/'processes').write_text(f'PID COMMAND\n1 init\n8 {cmd}\n')
            self.assertNotEqual(0, self.call('apply', self.names[1], check=False).returncode)
            self.assertFalse((self.mod/'calls').exists())
            self.assertEqual('general', (self.mod/'config/current-strategy').read_text().strip())
        (self.mod/'processes').write_text(f'PID COMMAND\n1 init\n8 /system/bin/sh -c echo {self.mod}/system/bin/zapret start\n10 /system/bin/sh {self.mod}/zapret/zapret.sh\n11 {self.mod}/nfqws\n')
        self.call('apply', self.names[1])

    def test_startup_never_executes_module_and_preserves_catalog_fingerprint(self):
        (self.mod / 'common.sh').write_text('echo source-called > "$MODPATH/common-called"\nexit 91\n')
        # Even the migration fallback must not run, including on older layouts.
        (self.mod / 'config/current-strategy').unlink()
        cli = self.mod / 'system/bin/zapret'
        cli.write_text(FAKE.replace('status) cat', 'status) sleep 30; cat'))
        for n in range(300):
            (self.mod / 'strategy' / f'alt-{n:03}.sh').write_text(f'# strategy {n}\n')
        # Compare with the previous fingerprint, including spaces, apostrophes
        # and dollar signs: saved ratings must not become stale after this fix.
        old = subprocess.check_output(['/bin/sh', '-c', '''
{ sed -n 's/^versionCode=//p' "$POCKET_TV_MODULE/module.prop"
for f in "$POCKET_TV_MODULE/strategy/"*.sh; do sha256sum "$f"; done
} | sha256sum
'''], env=self.env, text=True).split()[0]
        state = self.call('state', 'full').stdout
        self.assertIn('@@CATALOG_ID ' + old, state)
        self.assertIn('@@SERVICE running', state)
        self.assertEqual(302, state.count('@@STRATEGY '))
        self.assertFalse((self.mod / 'calls').exists(), 'Status must not run the migrating CLI')
        self.assertFalse((self.mod / 'common-called').exists())
        self.assertEqual(['UPDATE', 'MODULE', 'TEST', 'END'],
                         [line.split()[-1] for line in state.splitlines() if line.startswith('@@SECTION ')])
        quick = self.call('state', 'quick').stdout
        self.assertNotIn('@@STRATEGY ', quick)
        self.assertNotIn('@@CATALOG_ID ', quick)
        self.assertIn('@@STATE idle', quick)
        self.assertFalse((self.mod / 'calls').exists())

    def test_uninitialized_catalog_reads_bundled_layout_without_migration(self):
        (self.mod / 'strategy').rename(self.mod / 'zapret')
        (self.mod / 'zapret/zapret.sh').write_text('# supervisor, not a strategy\n')
        (self.mod / 'zapret/make-unkillable.sh').write_text('# helper, not a strategy\n')
        (self.mod / 'common.sh').write_text('exit 91\n')
        out = self.call('state', 'full').stdout
        names = [line.removeprefix('@@STRATEGY ') for line in out.splitlines() if line.startswith('@@STRATEGY ')]
        self.assertEqual(sorted(self.names), names)
        self.assertFalse((self.mod / 'strategy').exists(), 'Reading must not migrate the layout')
        self.assertFalse((self.mod / 'calls').exists())

    def test_process_snapshot_classifies_services_without_matching_command_text(self):
        path = self.mod / 'processes'
        for processes, expected in [
            (f'10 /system/bin/sh {self.mod}/zapret/zapret.sh\n11 {self.mod}/nfqws2', 'running'),
            (f'10 /system/bin/sh {self.mod}/zapret/zapret.sh', 'degraded'),
            ('11 /somewhere/dnscrypt-proxy', 'degraded'),
            (f'10 /system/bin/sh -c echo {self.mod}/zapret/zapret.sh\n11 /system/bin/cat {self.mod}/nfqws', 'stopped'),
            ('1 init', 'stopped'),
        ]:
            with self.subTest(expected=expected, processes=processes):
                path.write_text('PID COMMAND\n' + processes + '\n')
                self.assertIn('@@SERVICE ' + expected, self.call('inspect').stdout)
        path.write_text('PID COMMAND\n')
        self.assertNotEqual(0, self.call('inspect', check=False).returncode)

    def test_hung_process_reader_is_bounded_and_does_not_change_service(self):
        (self.bin / 'ps').write_text('#!/bin/sh\nexec sleep 30\n')
        start = time.monotonic()
        reply = self.call('state', 'full', check=False)
        self.assertNotEqual(0, reply.returncode)
        self.assertLess(time.monotonic() - start, 9)
        self.assertIn('@@PHASE service', reply.stderr)
        self.assertIn('состояние сервиса', reply.stderr)
        self.assertFalse((self.mod / 'calls').exists())
        self.assertEqual('running', (self.mod / 'state').read_text().strip())

    def test_final_row_transfers_cleanup_before_first_video_trial(self):
        # The old tester's cleanup would take ten minutes. Keep the actual
        # handoff, parent process, service gates and video trial protocol.
        for n in range(298):
            (self.mod/'strategy'/f'item-{n}.sh').write_text('# test\n')
        bridge = BRIDGE.read_text()
        handoff = bridge.split('# SV_HANDOFF_BEGIN\n')[1].split('# SV_HANDOFF_END')[0]
        fake = handoff + r'''
sv_tick() { sed 's/.*) //' "/proc/$1/stat" | awk '{print $20}'; }
sv_measured=1
TEST_RESTORE_STACK=0
while IFS= read -r name; do
    printf '@@RESULT OK 3 4 2 4 4 4 %s\n' "$name"
done < "$ZAPRET_TEST_STRATEGIES"
sv_net_handoff || { echo "- Stopping DNSCrypt started for test"; sleep 600; exit 1; }
'''
        (self.mod/'tester').write_text(fake)
        # Stub only pinned runner generation. The parent still has to call
        # the guarded verb and must not promote a single partially closed run.
        fixture = r'''
prepare_network_runner() { cp "$MOD/tester" "$1"; }
prepare_restart_runner() {
    cat > "$1" <<'STUB'
[ "$1" = sv-safe-stop ] || exit 1
echo guarded >> "$POCKET_TV_MODULE/calls"
echo stopped > "$POCKET_TV_MODULE/state"
STUB
}
'''
        script = self.base/'handoff.sh'
        gate = '[ "$(id -u)" = 0 ] || fail'
        script.write_text(bridge.replace(gate, fixture + gate))
        subprocess.run(['sh',script,'launch-test','youtube','full'],env=self.env,check=True,timeout=10)
        state = self.done(timeout=8)
        self.assertIn('@@STATE completed',state)
        self.assertIn('@@RESTORE ok',state)
        self.assertEqual(300,state.split('@@LOGTAIL')[0].count('@@RESULT OK'))
        self.assertIn('передана SV Pocket', self.call('log').stdout)
        self.assertEqual(['stop','guarded','start'],(self.mod/'calls').read_text().splitlines())
        catalog = (self.base/'data/session/catalog-id').read_text().strip()
        self.assertIn('@@VIDEO ready', self.call('video-transition','try','full',catalog,'general','item-0').stdout)

    def test_user_stop_after_last_row_preserves_rank_but_blocks_auto_video(self):
        cli = self.mod/'system/bin/zapret'
        cli.write_text(FAKE.replace('exit "${FAKE_TEST_EXIT:-0}"','echo "- Stopping DNSCrypt started for test"; sleep 600'))
        self.call('launch-test','youtube','closed')
        self.assertIn('@@RESULT OK',self.call('poll').stdout)
        self.call('cancel-test')
        state = self.done(timeout=10)
        self.assertIn('@@STATE cancelled',state)
        self.assertIn('@@RESTORE ok',state)
        self.assertEqual(2,state.split('@@LOGTAIL')[0].count('@@RESULT OK'))
        catalog = (self.base/'data/session/catalog-id').read_text().strip()
        trial = ('video-transition','try','closed',catalog,'general',self.names[1])
        self.assertIn('@@VIDEO changed', self.call(*trial).stdout)
        self.assertIn('@@VIDEO ready', self.call(*trial,'direct').stdout)

    def test_legacy_hung_dns_cleanup_is_bounded_and_cannot_pass(self):
        cli = self.mod/'system/bin/zapret'
        cli.write_text(FAKE.replace('exit "${FAKE_TEST_EXIT:-0}"','echo "- Stopping DNSCrypt started for test"; sleep 600'))
        script = self.base/'legacy.sh'
        script.write_text(BRIDGE.read_text().replace('sv_elapsed "$closing" 30','sv_elapsed "$closing" 1')
            .replace('closing=; next_check=5','closing=; next_check=1'))
        subprocess.run(['sh',script,'launch-test','youtube','legacy'],env=self.env,check=True,timeout=10)
        state = self.done(timeout=12)
        self.assertIn('@@STATE failed',state)
        self.assertIn('@@EXIT 124',state)
        self.assertIn('@@RESTORE ok',state)
        self.assertIn('@@CANCEL_REQUESTED 0',state)

    def test_failed_or_unconfirmed_final_stop_cannot_start_another_service(self):
        cli = self.mod/'system/bin/zapret'
        for fail in ('exit 7', 'echo running > "$mod/state"; exit 0'):
            (self.mod/'calls').write_text('')
            cli.write_text(FAKE.replace('stop) echo stopped', '''stop)
   if [ -e "$mod/once" ]; then '''+fail+'''; fi
   touch "$mod/once"
   echo stopped'''))
            self.call('launch-test','youtube','bad-stop')
            out = self.done()
            self.assertIn('@@STATE failed',out)
            self.assertIn('@@RESTORE failed',out)
            self.assertNotIn('start',(self.mod/'calls').read_text().splitlines())
            (self.mod/'once').unlink()
            (self.mod/'state').write_text('running\n')

    def test_detached_test_survives_client_exit_and_preserves_strategy(self):
        self.call('launch-test', 'youtube', 'test-one')
        out = self.done()
        self.assertIn('@@STATE completed', out)
        self.assertEqual(2, sum(line.startswith('@@RESULT ') for line in out.split('@@LOGTAIL')[0].splitlines()))
        self.assertIn('@@RESTORE ok', out)
        self.assertEqual('running', (self.mod / 'state').read_text().strip())
        self.assertEqual('general', (self.mod / 'config/current-strategy').read_text().strip())
        self.assertIn('@@ID test-one', self.call('poll').stdout)

    def test_cancellation_and_busy_guard_restore_service(self):
        self.env['FAKE_TEST_DELAY'] = '6'
        self.call('launch-test', 'all', 'cancel-test')
        self.assertNotEqual(0, self.call('apply', 'general', check=False).returncode)
        self.assertNotEqual(0, self.call('launch-test', 'all', 'second', check=False).returncode)
        calls_before = (self.mod / 'calls').read_text().splitlines().count('status')
        reply = self.call('cancel-test').stdout
        self.assertIn('@@CANCEL_REQUESTED 1', reply)
        self.assertIn('@@STATE cancelled', self.done(timeout=8))
        self.assertEqual(calls_before, (self.mod / 'calls').read_text().splitlines().count('status'))
        self.assertEqual('running', (self.mod / 'state').read_text().strip())

    def test_failure_keeps_results_and_stopped_service_stopped(self):
        self.env['FAKE_TEST_EXIT'] = '7'
        (self.mod / 'state').write_text('stopped\n')
        self.call('launch-test', 'all', 'failure')
        out = self.done()
        self.assertIn('@@STATE failed', out)
        self.assertIn('@@EXIT 7', out)
        self.assertIn('@@RESULT OK', out)
        self.assertEqual('stopped', (self.mod / 'state').read_text().strip())

    def test_cancel_can_stop_a_tester_ignoring_term(self):
        self.env['FAKE_STUBBORN'] = '1'
        self.env['FAKE_TEST_DELAY'] = '30'
        self.call('launch-test', 'all', 'stubborn')
        self.call('cancel-test')
        out = self.done(timeout=10)
        self.assertIn('@@STATE cancelled', out)
        self.assertEqual('running', (self.mod / 'state').read_text().strip())

    def test_cancellation_exposes_restoration_without_losing_results(self):
        cli = self.mod / 'system/bin/zapret'
        cli.write_text(FAKE.replace('start|restart) echo running', 'start|restart) sleep 3; echo running'))
        self.env['FAKE_TEST_DELAY'] = '30'
        self.call('launch-test', 'all', 'restore-stage')
        session = self.base / 'data/session'
        with (session / 'test.log').open('a') as log:
            log.write('@@RESULT OK 1 4 2 4 3 4 finished-before-cancel\n')
        self.call('cancel-test')
        deadline = time.monotonic() + 6
        while time.monotonic() < deadline:
            state = self.call('poll').stdout
            if '@@STATE restoring' in state and '@@RESTORE_STEP start' in state:
                break
            time.sleep(.1)
        self.assertIn('@@STATE restoring', state)
        self.assertIn('@@CANCEL_REQUESTED 1', state)
        self.assertIn('@@RESTORE_STEP start', state)
        self.assertNotEqual(0, self.call('launch-test', 'all', 'must-wait', check=False).returncode)
        final = self.done(timeout=8)
        self.assertIn('@@STATE cancelled', final)
        self.assertIn('@@RESULT OK 1 4 2 4 3 4 finished-before-cancel', final)
        self.assertIn('@@RESTORE ok', final)

    def test_stale_owner_is_not_running_or_killed(self):
        self.call('launch-test', 'youtube', 'stale')
        self.done()
        session = self.base / 'data/session'
        (session / 'state').write_text('running\n')
        (session / 'owner').write_text(f'{os.getpid()} 1 previous-boot\n')
        self.assertIn('@@STATE interrupted', self.call('poll').stdout)
        self.assertNotEqual(0, self.call('cancel-test', check=False).returncode)

    def test_wrong_module_is_rejected_without_actions(self):
        (self.mod / 'module.prop').write_text('author=someone_else\n')
        self.assertNotEqual(0, self.call('start', check=False).returncode)
        self.assertFalse((self.mod / 'calls').exists())

    def test_missing_termux_library_uses_bundled_runtime(self):
        broken = self.mod / 'curl'
        broken.write_text('#!/bin/sh\necho \'CANNOT LINK EXECUTABLE curl: library "libcurl.so" not found\' >&2\nexit 127\n')
        broken.chmod(0o700)
        self.call('launch-test', 'youtube', 'fallback')
        self.assertIn('@@STATE completed', self.done())
        log = self.call('log').stdout
        self.assertIn('libcurl.so', log)
        self.assertIn('Using curl: ' + str(self.base / 'data/runtime/curl'), log)
        self.assertEqual('running', (self.mod / 'state').read_text().strip())

    def test_preflight_failure_preserves_previous_results_and_service(self):
        self.call('launch-test', 'youtube', 'previous')
        self.assertIn('@@STATE completed', self.done())
        calls = (self.mod / 'calls').read_text()
        native = pathlib.Path(self.env['POCKET_TV_CURL_SOURCE'])
        native.write_text('#!/bin/sh\necho "CANNOT LINK: missing dependency" >&2\nexit 127\n')
        result = self.call('launch-test', 'youtube', 'must-not-replace', check=False)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('сервис и прошлый рейтинг сохранены', result.stderr)
        self.assertEqual(calls, (self.mod / 'calls').read_text())
        out = self.call('poll').stdout
        self.assertIn('@@ID previous', out)
        self.assertIn('@@STATE completed', out)
        self.assertEqual('running', (self.mod / 'state').read_text().strip())
        self.assertIn('missing dependency', self.call('log').stdout)
        self.assertIn('curl 8.22.0', subprocess.check_output([str(self.base / 'data/runtime/curl'), '--version'], text=True))

    def test_runtime_passes_exact_probe_arguments_ca_and_exit_code(self):
        self.call('launch-test', 'youtube', 'curl-arguments')
        self.assertIn('@@STATE completed', self.done())
        runtime = self.base / 'data/runtime'
        (runtime / 'curl.bin').write_text("#!/bin/sh\nprintf '%s\\000' \"$@\"\nexit 28\n")
        args = ['-IsS', '-m', '8', '--tlsv1.2', '--tls-max', '1.2', '-w', '%{http_code}', "https://example.org/a?x=1&y=2", '', 'quote $ and space']
        expected = b'\0'.join(s.encode() for s in ['--disable','--cacert',str(runtime/'ca-bundle.pem'),*args]) + b'\0'
        for cmd in ([str(runtime/'curl')], ['/bin/sh','runtime/curl']):
            probe = subprocess.run([*cmd,*args], cwd=runtime.parent, capture_output=True, timeout=5)
            self.assertEqual(28,probe.returncode)
            self.assertEqual(expected,probe.stdout)
            self.assertEqual(b'',probe.stderr)

class UpdateBridgeTest(BridgeTest):
    # Only run update-specific cases in this subclass.
    def test_update_is_detached_preserves_backup_and_requires_reboot(self):
        package = self.base / 'pocket.zip'; package.write_bytes(b'fixture archive')
        magisk = self.base / 'magisk'
        magisk.write_text('\n'.join([
            '#!/bin/sh', 'sleep 2',
            'mkdir -p "$POCKET_TV_STAGING"',
            'printf "id=zapret\\nversion=v72\\nversionCode=72\\nauthor=sevcator\\n" > "$POCKET_TV_STAGING/module.prop"',
            'echo installed > "$POCKET_TV_MODULE/installer-called"', 'exit 0', ''
        ])); magisk.chmod(0o700)
        self.env['POCKET_TV_MAGISK'] = str(magisk)
        digest = hashlib.sha256(package.read_bytes()).hexdigest()
        self.call('install-update', str(package), '72', digest)
        self.assertNotEqual(0, self.call('apply', 'general', check=False).returncode)
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            status = self.call('update-status').stdout
            if '@@UPDATE_STATE pending_reboot' in status: break
            time.sleep(.1)
        self.assertIn('@@UPDATE_STATE pending_reboot', status)
        self.assertNotEqual(0, self.call('launch-test', 'youtube', 'blocked', check=False).returncode)
        self.assertNotEqual(0, self.call('install-update', str(package), '72', digest, check=False).returncode)
        self.assertEqual('general', (self.mod / 'config/current-strategy').read_text().strip())
        with tarfile.open(self.base / 'data/update/before-update.tar.gz') as archive:
            self.assertEqual(b'general\n', archive.extractfile('./config/current-strategy').read())
        (self.mod / 'module.prop').write_text((self.base / 'staging/module.prop').read_text())
        (self.base / 'staging/module.prop').unlink()
        (self.base / 'data/update/boot').write_text('previous-boot')
        self.assertIn('@@UPDATE_STATE completed', self.call('update-status').stdout)

    def test_bad_digest_and_downgrade_never_invoke_installer(self):
        package = self.base / 'pocket.zip'; package.write_bytes(b'fixture')
        magisk = self.base / 'magisk'; magisk.write_text('#!/bin/sh\ntouch "$POCKET_TV_MODULE/installer-called"\n'); magisk.chmod(0o700)
        self.env['POCKET_TV_MAGISK'] = str(magisk)
        self.assertNotEqual(0, self.call('install-update', str(package), '72', '0' * 64, check=False).returncode)
        digest = hashlib.sha256(package.read_bytes()).hexdigest()
        self.assertNotEqual(0, self.call('install-update', str(package), '71', digest, check=False).returncode)
        self.assertFalse((self.mod / 'installer-called').exists())
        self.assertEqual('running', (self.mod / 'state').read_text().strip())

    def test_failed_installer_is_not_reported_as_ready_to_reboot(self):
        package = self.base / 'pocket.zip'; package.write_bytes(b'fixture')
        magisk = self.base / 'magisk'
        magisk.write_text('#!/bin/sh\nmkdir -p "$POCKET_TV_STAGING"\nprintf "versionCode=72\\n" > "$POCKET_TV_STAGING/module.prop"\nexit 7\n'); magisk.chmod(0o700)
        self.env['POCKET_TV_MAGISK'] = str(magisk)
        self.call('install-update', str(package), '72', hashlib.sha256(package.read_bytes()).hexdigest())
        self.assertIn('@@UPDATE_STATE failed', self.call('update-status').stdout)

    def test_catalog_change_invalidates_previous_fingerprint(self):
        before = next(x for x in self.call('inspect').stdout.splitlines() if x.startswith('@@CATALOG_ID '))
        (self.mod / 'strategy/general.sh').write_text('# changed strategy\n')
        after = next(x for x in self.call('inspect').stdout.splitlines() if x.startswith('@@CATALOG_ID '))
        self.assertNotEqual(before, after)

# Avoid rerunning the inherited lifecycle suite in the subclass.
for name in list(BridgeTest.__dict__):
    if name.startswith('test_') and name not in UpdateBridgeTest.__dict__:
        setattr(UpdateBridgeTest, name, None)

if __name__ == '__main__':
    unittest.main(verbosity=2)
