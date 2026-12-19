"""Exercise the full visible TV flow; only module calls/provider are substituted.
Last run uses the shipping Google IFrame adapter and records actual lab availability.
"""
import hashlib
import os
import tempfile
import json
import atexit
import shlex
import subprocess
import sys
import time
from pathlib import Path
import xml.etree.ElementTree as ET

PKG='com.slawa99.pockettv'
QA=next(Path('pocket-tv/build/outputs/apk/upgradeQa').glob('*.apk'))
REPORT=Path('pocket-tv/build/reports/native/video-tournament.txt')
REPORT.parent.mkdir(parents=True,exist_ok=True)
REPORT.write_text('')
def note(s):
    print(s,flush=True)
    with REPORT.open('a') as f: print(s,file=f)
def adb(*args, check=True):
    return subprocess.run(['adb',*map(str,args)],text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=45,check=check).stdout
def sh(*args,check=True): return adb('shell',shlex.join(args),check=check)
def priv(*args,check=True):return sh('run-as',PKG,*args,check=check)
def data(name):return priv('cat','files/'+name,check=False).strip()
def record(key="run"):
    raw=priv('cat','shared_prefs/video_tournament.xml',check=False)
    try:
        return json.loads(ET.fromstring(raw).find(f"string[@name='{key}']").text)
    except (AttributeError,ValueError,ET.ParseError):return {}
def until(fun,seconds,why):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        result=fun()
        if result:return result
        time.sleep(.35)
    raise AssertionError(why+'; state='+repr(record())+'; events='+data('qa-events')+'; activity='+sh('dumpsys','activity','activities')[-1700:])
def key(name):
    sh('input','keyevent','KEYCODE_'+name);time.sleep(.24)
def screen():
    sh('uiautomator','dump','/sdcard/svp-video-window.xml',check=False)
    try:return list(ET.fromstring(sh('cat','/sdcard/svp-video-window.xml',check=False)).iter('node'))
    except ET.ParseError:return []
def visible_strategy_titles(names):
    container = next((n for n in screen() if n.get('class') == 'android.widget.ListView'), None)
    if container is None:
        return []
    titles = [n.get('text', '') for n in container.iter('node')]
    return [t for t in titles if t.partition('·')[0].strip() in names]
def focus(label, directions):
    target=label.casefold(); seen=[]
    for direction in [*directions,None]:
        nodes=screen()
        focused=[n.get('text','') for n in nodes if n.get('focused')=='true']
        seen.append(focused)
        if any(x.casefold()==target for x in focused):return
        if direction:key(direction)
    screenshot('video-focus-failure.png')
    raise AssertionError('D-pad could not focus '+label+'; focus='+str(seen)+'; visible='+str([n.get('text') for n in nodes if n.get('text')]))
def tap(label):
    # Android TV can consume the first touch just to move focus. Activate the
    # focused native control with OK; TAB cycles the standard AlertDialog buttons.
    focus(label,['TAB']*9);key('DPAD_CENTER')
def launch():sh('am','start','-W','-n',PKG+'/.MainActivity')
def open_tests():
    key('DPAD_LEFT')
    focus('Подбор',['DPAD_DOWN']*3+['DPAD_UP']*3);key('DPAD_CENTER')
def screenshot(name):
    pic=Path('pocket-tv/screenshots')/name;pic.parent.mkdir(exist_ok=True)
    pic.write_bytes(subprocess.check_output(['adb','exec-out','screencap','-p']))
def failure_trace(ty,value,tb):
    try:
        if isinstance(value, subprocess.CalledProcessError):
            print('ADB:', value.output, flush=True)
        log=(REPORT.parent/'video-logcat.txt').read_text(errors='replace')
        print(log[-5500:],flush=True)
        if device_log.poll() is None:
            screenshot('video-failure-qa.png')
    finally:sys.__excepthook__(ty,value,tb)
with (REPORT.parent/'video-logcat.txt').open('w') as stream:
    device_log = subprocess.Popen(['adb', 'logcat', '-T', '1', '-s', 'SVVideo:I', 'AndroidRuntime:E',
                                   'ActivityTaskManager:I', 'FatalSignal:F', 'libc:F'], stdout=stream, stderr=stream)
atexit.register(device_log.terminate)
sys.excepthook=failure_trace
sh('settings','put','system','accelerometer_rotation','0')
sh('settings','put','system','user_rotation','0')
sh('wm','size','1920x1080');sh('wm','density','320')
# Keep external launch tests on an isolated AOSP runner. Use the exact stable
# APK when it is available for this ABI. Test both launch categories even
# when the store is down or only has a native ARM build.
def launcher_fixture(tmp, pkg, category):
    sdk=Path(os.environ['ANDROID_HOME'])
    tools=sorted(p for p in (sdk/'build-tools').iterdir() if (p/'aapt2').exists())[-1]
    manifest=tmp/'AndroidManifest.xml'
    manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{pkg}">
        <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>
        <application android:hasCode="false" android:label="QA player">
          <activity android:name="android.app.Activity" android:exported="true">
            <intent-filter><action android:name="android.intent.action.MAIN"/>
              <category android:name="android.intent.category.{category}"/>
            </intent-filter>
          </activity>
        </application></manifest>""")
    apk=tmp/(pkg+'.apk')
    subprocess.run([tools/'aapt2','link','-I',sdk/'platforms/android-36/android.jar',
                    '--manifest',manifest,'-o',apk],check=True)
    # Android Gradle Plugin can keep its debug key in a private Gradle directory.
    # These ephemeral, no-code test launchers have their own unrelated test key.
    test_key=tmp/'launcher-test.p12'
    if not test_key.exists():
        subprocess.run(['keytool','-genkeypair','-keystore',test_key,'-storetype','PKCS12',
                        '-alias','test','-keyalg','RSA','-validity','2','-dname','CN=QA',
                        '-storepass','android','-keypass','android'],check=True)
    subprocess.run([tools/'apksigner','sign','--ks',test_key,'--ks-pass','pass:android',apk],check=True)
    assert 'Success' in adb('install',apk)

def verify_launcher(tmp, pkg, category, store=False):
    installed=False
    if store:
        digest='a91a1412dc43a2ae4fd2a1ab836fcbb9a0196cf45df17d3ee5d69ef491a4f28a'
        url='https://github.com/slawa99-prog/sv-store-catalog/releases/download/sv-apk-a91a1412dc43a2ae-d5dc616c7fa2/'+digest+'.apk'
        apk=tmp/'store.apk'
        if subprocess.run(['curl','-fsSL','--max-time','60',url,'-o',apk]).returncode==0:
            assert hashlib.sha256(apk.read_bytes()).hexdigest()==digest
            sdk=Path(os.environ['ANDROID_HOME'])
            aapt=sorted((sdk/'build-tools').glob('*/aapt'))[-1]
            info=subprocess.check_output([aapt,'dump','badging',apk],text=True)
            assert "package: name='"+pkg+"'" in info
            note('CPU: '+sh('getprop','ro.product.cpu.abilist').strip()+'; SmartTube APK: '+
                 ' '.join(x for x in info.splitlines() if x.startswith(('package:', 'native-code:', 'launchable-activity:', 'leanback-launchable-activity:'))))
            result=adb('install', apk,check=False)
            installed='Success' in result
            note('Verified SV Store package hash. Install on emulator: '+result.strip())
    if store and not installed:
        note('SV Store build was not installed on this image. Launcher fixture coverage is reported separately.')
        return
    if not installed: launcher_fixture(tmp,pkg,category)
    sh('am','force-stop',PKG)
    launch()
    until(lambda: any(n.get('text')=='SmartTube' for n in screen()),20,'No SmartTube shortcut')
    key('DPAD_LEFT');key('DPAD_RIGHT')
    focus('SmartTube',['DPAD_RIGHT','DPAD_RIGHT'])
    key('DPAD_CENTER')
    def front():
        return next((line for line in sh('dumpsys','activity','activities').splitlines()
            if ('topResumedActivity' in line or 'mResumedActivity' in line) and pkg+'/' in line),None)
    top=until(front,15,'SmartTube shortcut did not open '+pkg)
    note(('SV Store 32.80' if installed else category+' fixture')+' launched via remote OK: '+top.strip())
    if installed:
        time.sleep(3)
        screenshot('smarttube-from-home.png')
    adb('uninstall',pkg)

def verify_direct(interrupted):
    adb('uninstall',PKG,check=False)
    assert 'Success' in adb('install',QA)
    priv('sh','-c','mkdir -p files && touch files/qa-video-fixture'+(' files/qa-interrupted' if interrupted else ''))
    launch()
    until(lambda: any(n.get('text') == 'Открыть YouTube' for n in screen()), 20, 'Home not ready')
    open_tests()
    focus('Только видеотест',['DPAD_RIGHT']*3)
    if interrupted:
        assert any('300/300' in n.get('text','') for n in screen())
        screenshot('video-interrupted-300.png')
    else:
        screenshot('video-no-history.png')
    assert not record()
    key('DPAD_CENTER')
    if interrupted:
        assert any('сохранённому рейтингу' in n.get('text','') for n in screen())
        screenshot('video-interrupted-confirm.png')
    tap('Запустить')
    until(lambda:record().get('p')=='playing',30,'Manual playback not started')
    v=record()
    expected='2025_01_06' if interrupted else 'BASE'
    assert v['q'][0]==expected and v['o']==expected and v['catalogOnly']!=interrupted,v
    assert v['direct']==('interrupted-300' if interrupted else ''),v
    time.sleep(2);key('HOME')
    until(lambda:record().get('p')=='paused',20,'Manual playback not paused')
    assert data('qa-live')==data('qa-selection')==('2alt4' if interrupted else 'BASE')
    assert 'network' not in data('qa-events')
    note(('Interrupted 300/300' if interrupted else 'No prior session')+
        ': direct video started via D-pad, restored selection on Home without network scan. '+data('qa-events'))

adb('uninstall',PKG,check=False)
assert 'Success' in adb('install',QA)
priv('sh','-c','mkdir -p files && touch files/qa-video-fixture')
def repair_case(name, flags='', session=False, off=False):
    sh('am','force-stop',PKG)
    assert 'Success' in sh('pm','clear',PKG)
    priv('sh','-c','mkdir -p files && touch files/qa-video-fixture '+flags)
    if session: priv('sh','-c','printf repair > files/qa-session')
    if off: priv('sh','-c','printf off > files/qa-live')
    launch()
    label='Включить обход' if off else 'Открыть YouTube'
    until(lambda:any(n.get('text')==label for n in screen()),25,'Home not ready for '+name)
    key('DPAD_LEFT');key('DPAD_RIGHT')
    focus('Исправить YouTube',['DPAD_DOWN'])
    if name=='healthy': screenshot('repair-home.png')
    key('DPAD_CENTER')
    if name=='healthy':
        tap('Отмена')
        assert not record('repair') and not data('qa-events').strip().startswith(('try ','commit '))
        focus('Исправить YouTube',['DPAD_UP']*6+['DPAD_DOWN']*6)
        key('DPAD_CENTER')
    tap('Начать проверку')
    def repair(): return record("repair")
    until(lambda:repair().get('repair'),35,'No repair receipt for '+name+' '+str([n.get('text') for n in screen()]))
    if name in ('healthy','stop'):
        until(lambda:repair().get('p')=='playing',20,'No visible player')
        until(lambda:any(n.get('text','').startswith('Воспроизведение  ') for n in screen()),18,'Player failed to advance')
        if off: key('BACK')
        else: screenshot('repair-player.png')
    until(lambda:repair().get('p') in ['stopped','done','paused'],95,'No repair result for '+name)
    result=repair()
    events=priv('sh','-c','if [ -f files/qa-events ];then cat files/qa-events;fi').splitlines()
    note(name+': '+str(result)+' actions '+str(events))
    assert not record() and 'network' not in events
    if name=='healthy':
        assert result['p']=='done' and result['win']=='BASE' and not events and result['observeOnly']
    if name=='salvage':
        assert result['p']=='done' and result['win']=='B-slow' and result['q'][0]=='BASE'
        assert events==['try BASE','try A-network-first','try B-slow','commit B-slow'],events
        assert data('qa-live')==data('qa-selection')=='B-slow'
        until(lambda:any(n.get('text')=='Встроенный тест пройден' for n in screen()),20,'No confirmation')
        focus('Открыть YouTube',[])
        screenshot('repair-result.png')
        sh('am','force-stop',PKG)
        launch()
        until(lambda:any('Видео проверено' in n.get('text','') and 'B-slow' in n.get('text','') for n in screen()),
              25,'Fresh process lost the successful recovery on Home')
        assert record('repair') == result and not record() and data('qa-events').splitlines() == events
        screenshot('repair-reopened.png')
    if name=='exhaust':
        assert result['p']=='stopped' and result['exhausted'] and len(result['q'])==5
        assert events[-1].startswith('restore-on ') and data('qa-live')==data('qa-selection')=='BASE'
        until(lambda:any(n.get('text')=='Открыть полный подбор стратегий' for n in screen()),15,'No full scan offer')
        focus('Открыть полный подбор стратегий',[])
        screenshot('repair-exhausted.png')
    if name=='broken-final':
        assert result['p']=='stopped' and not result['win'] and not result['observeOnly']
        assert result['rows'][-1][:2]==['B-slow','post_failed'], result
        assert events[-2:]==['commit B-slow','restore-on B-slow'],events
        assert data('qa-live')==data('qa-selection')=='BASE'
        assert 'final=true invalid=true' in data('qa-covers')
        note('Thumbnail failed only AFTER service restart. Previous setting and service restored.')
    if name=='denied':
        assert result['p']=='stopped' and result['clip']==1 and '150' in result['msg']
        assert not result['rows'] and not events and not result['win']
    if name=='stop':
        assert result['p']=='stopped' and events==['try BASE','restore-off BASE']
        assert data('qa-selection')=='BASE' and data('qa-live')=='off'
if '--same' in sys.argv:
    legacy=next(Path('qa-legacy/pocket-tv/build/outputs/apk/upgradeQa').glob('*.apk'))
    adb('uninstall', PKG,check=False)
    assert 'Success' in adb('install',legacy)
    priv('sh','-c','mkdir -p files && touch files/qa-video-fixture files/qa-tv files/qa-events && printf 2alt4 > files/qa-selection && printf 2alt4 > files/qa-live')
    launch()
    until(lambda:any('2alt4' in n.get('text','') for n in screen()),24,'Missing original 2alt4')
    assert 'versionCode=19 ' in sh('dumpsys','package',PKG)
    screenshot('same-1213.png')
    key('HOME')
    sh('am','kill',PKG)
    stale='<map><string name="armed">old-request</string></map>'
    checkpoint='shared_prefs/video_tournament.xml'
    priv('sh','-c','mkdir -p shared_prefs && echo '+shlex.quote(stale)+' > '+checkpoint)
    assert 'Success' in adb('install','-r',QA)
    assert 'versionCode=41 ' in sh('dumpsys','package',PKG)
    time.sleep(5)
    assert not sh('pidof',PKG,check=False).strip()
    assert priv('cat',checkpoint).strip()==stale and not data('qa-events')
    assert data('qa-selection')==data('qa-live')=='2alt4'
    note('Before first launch: no app process, no command and no edits to 2alt4 or the legacy queue.')
    launch()
    until(lambda:any('2alt4' in n.get('text','') for n in screen()),24,'Upgrade lost 2alt4')
    assert data('qa-selection')==data('qa-live')=='2alt4' and not data('qa-events') and not record()
    assert 'old-request' not in priv('cat',checkpoint)
    screenshot('same-162.png')
    note('Android package upgrade 1.2.13 -> 1.7.4, simulated Pocket live and saved 2alt4 untouched. No command, scan or automatic video.')
    with tempfile.TemporaryDirectory() as tmp:
        # Run the actual reader on the AOSP runner. Only substitute package
        # resolution with the test shell's own UID and point it at two mock files.
        bridge=Path('pocket-tv/src/main/assets/pocket_bridge.sh').read_text()
        functions=bridge[bridge.index('tv_profile_groups() ('):bridge.index('# Local snapshot for the support log only.')]
        snippet=Path(tmp)/'tv-log-qa.sh'
        snippet.write_text(r'''
MOD=$(mktemp -d /data/local/tmp/svp-log.XXXXXXXX) || exit 1
trap 'rm -rf "$MOD"' EXIT
echo version=v74-sv1 > "$MOD/module.prop"
echo 'config="$config --filter-tcp=443 --hostlist=$MODPATH/list/list-google.txt --option=test --new"' > "$MOD/2alt4.sh"
cp "$MOD/2alt4.sh" "$MOD/twin.sh"
require_module() { test -f "$MOD/module.prop"; }
catalog_directory() { echo "$MOD"; }
tv_tcp_state() { echo off; }
tv_uid() { id -u; }
''' + functions + r'''
since=$(date +%s)000
log -p e -t SVReaderFixture 'ERR_CONNECTION_RESET https://sample.googlevideo.com/example-private-fixture' || exit 1
log -p w -t MediaCodec 'failed to set dataspace on surface (private-fixture)' || exit 1
log -p i -t MediaCodec 'Allocating component failed, try next one.' || exit 1
log -p e -t MediaCodec 'configure failed with err 0x80001000 video/av01' || exit 1
log -p i -t CCodec 'Created component [c2.android.vp9.decoder]' || exit 1
sleep 1
tv_evidence "$since"
''')
        remote='/data/local/tmp/svp-tv-log-qa.sh'
        adb('push',snippet,remote)
        aggregates=sh('/system/bin/sh',remote).splitlines()
        sh('rm','-f',remote)
        assert not any('private-fixture' in line for line in aggregates)
        assert '@@TV_LOG read' in aggregates and '@@TV_SIGNAL VIDEO_HOST 1' in aggregates,aggregates
        for code in ('DECODE 1','MC_CONFIG 1','MC_SURFACE 1','MC_RETRY 1','AV1 1','OPENED_VP9 1'):
            assert '@@TV_SIGNAL '+code in aggregates,aggregates
        assert '@@PROFILE 1 2alt4' in aggregates and '@@PROFILE 1 twin' in aggregates,aggregates
        note('AOSP Android logcat: UID/time-filtered synthetic media host failure detected, raw URL absent. Android awk matched duplicate profiles.')
        pkg='com.google.android.youtube.tv'
        launcher_fixture(Path(tmp),pkg,'LEANBACK_LAUNCHER')
        def resumed(package):
            return any(package+'/' in l for l in sh('dumpsys','activity','activities').splitlines() if 'ResumedActivity' in l)
        # A stale "running" state must not launch YouTube while a refresh is pending.
        key('DPAD_LEFT');key('DPAD_RIGHT')
        focus('Открыть YouTube',[])
        key('HOME')
        priv('touch','files/qa-hold-refresh')
        try:
            sh('am','start','-W','--activity-single-top','-n',PKG+'/.MainActivity')
            until(lambda:data('qa-reading')=='waiting',20,'Foreground refresh not held')
            until(lambda:any(n.get('text')=='Подождите…' and n.get('focused')=='true' for n in screen()),12,'Pending refresh did not retain focus')
            key('DPAD_CENTER')
            assert resumed(PKG) and not resumed(pkg) and not data('qa-events')
            assert data('qa-reading')=='waiting'
        finally:
            priv('rm','-f','files/qa-hold-refresh')
        until(lambda:any(n.get('text')=='Открыть YouTube' and n.get('focused')=='true' for n in screen()),20,'Refresh did not restore focused launcher')
        note('OK during a delayed status read kept Home focused and did not open the TV client.')
        events=[]
        smart='org.smarttube.stable'
        launcher_fixture(Path(tmp),smart,'LEANBACK_LAUNCHER')
        def check_return(package, label, command=None):
            until(lambda:resumed(package),18,'TV launch failed for '+package)
            key('BACK')
            until(lambda:resumed(PKG),15,'Pocket did not resume after '+package)
            nodes=until(lambda:[n for n in screen() if n.get('package')==PKG and n.get('text')==label
                                and n.get('focused')=='true' and n.get('enabled')=='true'],
                        24,'Missing remote focus after '+package+': '+label)
            assert len(nodes)==1
            assert_clean()
            if command: events.extend([command+' 2alt4','close-youtube'])
            assert data('qa-selection')==data('qa-live')=='2alt4'
            assert data('qa-events').splitlines()==events,data('qa-events')
            assert not record() and not record('repair')
        def assert_clean():
            labels=[n.get('text','') for n in screen()]
            assert labels and not any(l.startswith(('Как работает YouTube','Как прошла проверка YouTube TV',
                'Видео работает в YouTube?', 'С аккаунтом работает, без входа', 'Обычный ролик работает',
                'Не проверял','Без входа видео не идёт','Проверить YouTube TV','Открыть YouTube и проверить видео'))
                for l in labels), labels
            friendly=priv('cat','shared_prefs/friendly.xml',check=False)
            assert 'name="awaiting_video" value="true"' not in friendly
            assert 'tv_working_name' not in friendly and 'smart_name' not in friendly
            assert 'name="started"' not in priv('cat','shared_prefs/tv_trial.xml',check=False)

        # A plain player launch is never a successful video test. Returning must
        # leave the original action focused, with no pending trial or log read.
        assert_clean()
        key('DPAD_CENTER')
        check_return(pkg,'Открыть YouTube')
        key('DPAD_RIGHT')
        focus('SmartTube',[])
        key('DPAD_CENTER')
        check_return(smart,'SmartTube')
        screenshot('same-home-return.png')
        note('Home launches the TV and SmartTube fixtures without a survey, log read, score or settings change.')
        key('DPAD_LEFT');key('DPAD_LEFT')
        focus('Диагностика',['DPAD_DOWN']*3)
        key('DPAD_CENTER')
        focus('Исправить YouTube',[])
        assert_clean()
        screenshot('same-diagnostics.png')
        key('DPAD_DOWN');focus('Открыть YouTube',[])
        key('DPAD_CENTER')
        check_return(pkg,'Открыть YouTube')
        key('DPAD_DOWN');focus('Открыть SmartTube',[])
        key('DPAD_CENTER')
        check_return(smart,'Открыть SmartTube')
        note('Both launchers return to the same diagnostic shortcut with no request to score the player.')
        key('DPAD_LEFT')
        focus('Настройки',['DPAD_DOWN']*3)
        key('DPAD_CENTER')
        focus('Расширенные настройки',['DPAD_DOWN']*5)
        key('DPAD_CENTER')
        restart='Перезапустить 2alt4 и YouTube'
        focus(restart,['DPAD_DOWN']*6)
        screenshot('same-restart.png')
        key('DPAD_CENTER')
        tap('Перезапустить')
        check_return(pkg,restart,'reapply')
        note('Remote -> advanced settings -> same strategy restart -> stub TV client. No questionnaire or scan.')
        off='YouTube через TCP'
        on='YouTube через TCP · Включено'
        focus(off,['DPAD_DOWN']*2)
        screenshot('same-tcp-off.png')
        key('DPAD_CENTER')
        tap('Отмена')
        assert data('qa-events').splitlines()==events and resumed(PKG)
        for label,confirm,command,after in [(off,'Включить TCP','tv-tcp-on',on),(on,'Вернуть режим','tv-tcp-off',off)]:
            focus(label,[])
            key('DPAD_CENTER')
            tap(confirm)
            check_return(pkg,after,command)
            screenshot('same-'+command+'.png')
        priv('sh','-c','[ ! -e files/qa-tv-tcp ]')
        note('Cancel preserved settings. Only explicit TCP mode changes relaunched the fixture, preserving 2alt4. '+str(events))

        # Only an explicit selection may change this setup. Keep the one-step
        # rollback available even though "did the video work?" is gone.
        focus('Стратегии',['DPAD_UP']*6)
        key('DPAD_CENTER')
        focus('Подбор стратегий',[])
        key('DPAD_DOWN');key('DPAD_CENTER')
        tap('Выбрать и перезапустить')
        until(lambda:data('qa-selection')==data('qa-live')=='A-network-first',18,'Manual selection failed')
        until(lambda:any('A-network-first' in n.get('text','') and 'ВЫБРАНА' in n.get('text','')
                         for n in screen()),18,'Active strategy label did not refresh')
        assert_clean()
        events.append('apply A-network-first')
        assert data('qa-events').splitlines()==events,data('qa-events')
        key('DPAD_CENTER')
        choices=[n.get('text','').casefold() for n in screen() if n.get('class')=='android.widget.Button']
        assert sorted(choices)==sorted(['открыть youtube','закрыть']),choices
        key('BACK');key('BACK')
        focus('Вернуть прежнюю стратегию · 2alt4',['DPAD_DOWN']*12)
        key('DPAD_CENTER')
        tap('Вернуть')
        until(lambda:data('qa-selection')==data('qa-live')=='2alt4',18,'Return to 2alt4 failed')
        events.append('apply 2alt4')
        assert data('qa-events').splitlines()==events and not record() and not record('repair')
        assert_clean()
        note('Explicit manual selection and rollback kept working without surveys, player launches, or network scans.')

        # A launcher alone cannot play a watch URI. With no verified native
        # signals, one-tap recovery must still test the original strategy.
        sh('am','force-stop',PKG)
        launch()
        until(lambda:any(n.get('text')=='Открыть YouTube' for n in screen()),24,'Home did not reload')
        key('DPAD_LEFT');key('DPAD_RIGHT')
        focus('Исправить YouTube',['DPAD_DOWN'])
        key('DPAD_CENTER')
        tap('Начать проверку')
        until(lambda:record('repair').get('p')=='done',85,'Fallback did not complete')
        result=record('repair')
        assert result['observeOnly'] and result['win']=='2alt4' and result['webOnly'] and not result['nativeTv'],result
        assert 'final=false invalid=false' in data('qa-covers')
        until(lambda:any(n.get('text')=='Встроенный тест пройден' for n in screen()),20,'No fallback label')
        assert_clean()
        assert not record() and data('qa-selection')==data('qa-live')=='2alt4'
        assert data('qa-events').splitlines()==events,data('qa-events')
        screenshot('same-fallback.png')
        note('Launcher-only TV fixture. Embedded playback plus covers verified without reconfiguring 2alt4.')
    sys.exit(0)

if '--recovery' in sys.argv:
    # Upgrade in place over a real 1.7.0 install. Model a failed restore on a
    # now-obsolete catalog with an intact, separate 300-row network receipt.
    old=next(Path('qa-stuck/pocket-tv/build/outputs/apk/upgradeQa').glob('*.apk'))
    adb('uninstall',PKG)
    assert 'Success' in adb('install',old)
    assert 'versionCode=37 ' in sh('dumpsys','package',PKG)
    names=['2025_01_06','2alt2','2alt3','2alt4','2alt5']+['ALT'+str(i) for i in range(6,301)]
    checkpoint=dict(id='interrupted-300',cat='before-update',orig=names[0],on=True,q=names,net=123,
                    p='recover',o='2alt4',t='',meterRevision=3,nativeTv=True,webOnly=False,
                    rows=[[name,'pass',ms,'',ms,0] for name,ms in zip(names,[12930,7987,19325])],
                    msg='Не удалось восстановить обход. Проверьте Magisk и повторите восстановление. Предыдущая операция ещё выполняется.')
    xml=ET.Element('map')
    ET.SubElement(xml,'string',name='run').text=json.dumps(checkpoint,ensure_ascii=False)
    priv('sh','-c','mkdir -p files shared_prefs && touch files/qa-video-fixture files/qa-interrupted files/qa-module-busy '
         '&& printf 2alt4 >files/qa-selection && printf 2alt4 >files/qa-live && : >files/qa-events && echo '+
         shlex.quote(ET.tostring(xml,encoding='unicode'))+' >shared_prefs/video_tournament.xml')
    assert record()==checkpoint
    assert 'Success' in adb('install','-r',QA)
    assert 'versionCode=41 ' in sh('dumpsys','package',PKG) and record()==checkpoint
    def interrupted_screen():
        launch()
        until(lambda:any(n.get('text')=='К проверке' for n in screen()),25,'Missing interrupted Home')
        open_tests()
        focus('Прерванный тест',['DPAD_RIGHT']*3)
        labels=[n.get('text','') for n in screen()]
        assert 'Видеотест прерван' in labels and any('300/300' in l for l in labels),labels
        assert not any('Этап 2 из 2' in l or 'Проверьте Magisk' in l for l in labels),labels
    interrupted_screen()
    assert not data('qa-events')
    screenshot('interrupted-after-upgrade.png')
    key('DPAD_CENTER')
    tap('Вернуть настройки')
    until(lambda:record().get('p')=='recover' and 'Модуль занят' in record().get('msg',''),12,'Busy retry was lost')
    assert data('qa-events')=='busy restore-on 2alt4',data('qa-events')
    sh('am','force-stop',PKG)
    interrupted_screen()
    key('DPAD_CENTER')
    screenshot('interrupted-cancel.png')
    tap('Назад')
    assert record().get('p')=='recover'
    tap('Прерванный тест')
    tap('Отменить тест')
    until(lambda:any(n.get('text')=='Только видеотест' and n.get('focused')=='true' for n in screen()),20,'No D-pad focus after discard')
    assert not record() and data('qa-selection')==data('qa-live')=='2alt4'
    assert data('qa-events')=='busy restore-on 2alt4',data('qa-events')
    screenshot('interrupted-dismissed.png')
    # A busy FIRST trial never touched the service, so there is no rollback.
    key('DPAD_CENTER'); tap('Запустить')
    until(lambda:record().get('p')=='stopped',20,'First busy trial trapped in recovery')
    assert not record()['o'] and not record()['rows']
    assert data('qa-events').splitlines()==['busy restore-on 2alt4','busy try 2025_01_06'],data('qa-events')
    priv('rm','files/qa-module-busy')
    priv('touch','files/qa-module-timeout')
    sh('am','force-stop',PKG); launch()
    until(lambda:any(n.get('text')=='Открыть YouTube' for n in screen()),20,'Recovered Home unavailable')
    open_tests(); tap('Только видеотест'); tap('Запустить')
    until(lambda:record().get('p')=='paused',30,'Missing switch reply did not pause after rollback')
    v=record()
    assert not v['rows'] and not v['o'] and v['orig']=='2alt4' and len(v['q'])==300,v
    assert data('qa-selection')==data('qa-live')=='2alt4'
    assert data('qa-events').splitlines()[-2:]==['timeout try 2025_01_06','restore-on 2025_01_06'],data('qa-events')
    def resume_focused():
        return any(n.get('text')=='Продолжить видеотест' and n.get('focused')=='true' for n in screen())
    until(resume_focused,20,'D-pad not on Resume after timeout')
    key('DPAD_CENTER'); tap('Продолжить')
    until(lambda:record().get('p')=='playing',30,'Fresh player not started after resume')
    v=record()
    assert v['orig']=='2alt4' and v['o']==names[0] and not v['rows'] and len(v['q'])==300 and not v['catalogOnly'],v
    time.sleep(2); key('HOME')
    until(lambda:record().get('p')=='paused',25,'Home failed to pause new test')
    assert data('qa-selection')==data('qa-live')=='2alt4'
    assert data('qa-events').splitlines()==['busy restore-on 2alt4','busy try 2025_01_06','timeout try 2025_01_06','restore-on 2025_01_06','try 2025_01_06','restore-on 2025_01_06'],data('qa-events')
    # Load the 1.7.3 interruption pattern without replacing real user data.
    # Four passes, one missing measurement and five missing starts.
    sh('am','force-stop',PKG)
    prior=record()
    q=prior['q']
    starts={1:20836,5:9489,6:9431,8:9853}
    measured=[[n,'pass',starts[i],'',starts[i],0] if i in starts
              else [n,'unmeasured' if i==7 else 'no_start',0,'',0,0] for i,n in enumerate(q[:10])]
    prior.update(p='recover',o=q[10],nativeTv=True,webOnly=False,rows=measured,
                 msg='Возврат настроек не завершён. Модуль занят.')
    xml=ET.Element('map')
    ET.SubElement(xml,'string',name='run').text=json.dumps(prior,ensure_ascii=False)
    priv('sh','-c','touch files/qa-stop-failed && echo '+
         shlex.quote(ET.tostring(xml,encoding='unicode'))+' >shared_prefs/video_tournament.xml')
    interrupted_screen()
    key('DPAD_CENTER'); tap('Вернуть настройки')
    until(resume_focused,20,'Matching recovery did not offer to resume')
    assert record()['rows']==measured and record()['q']==q and not record()['o']
    screenshot('timeout-resume.png')
    key('DPAD_CENTER'); tap('Продолжить')
    until(lambda: data('qa-events').splitlines()[-2:]==['stop-failed try '+q[10],'restore-on '+q[10]]
          and record().get('p')=='paused',25,'Did not retry the unmeasured eleventh switch')
    assert record()['rows']==measured and record()['q']==q and not record()['o']
    assert data('qa-selection')==data('qa-live')=='2alt4'
    assert 'остановить прежнюю службу' in record()['msg'] and 'network' not in data('qa-events').splitlines()
    until(resume_focused,20,'Resume not focused after failed stop')
    note('Four passes and six missing measurements retained through recovery and stop deadline. Retry index 11/300. Original restored.')
    note('1.7.0 -> 1.7.4, obsolete checkpoint. Explicit retry busy, Back, cancel, automatic D-pad focus, busy first trial, timeout, rollback, resume the same candidate, fresh player with 300 saved ratings and 2alt4 restored. No network rerun.')
    sys.exit(0)

if '--covers' in sys.argv:
    priv('touch','files/qa-no-cover')
    launch()
    until(lambda:any(n.get('text')=='Открыть YouTube' for n in screen()),25,'Home not ready')
    open_tests()
    focus('Только видеотест',['DPAD_RIGHT']*3)
    key('DPAD_CENTER')
    tap('Запустить')
    until(lambda:record().get('rows'),55,'No cover verdict')
    row=record()['rows'][0]
    assert row[0:2]==['BASE','no_cover'] and '2/2' in row[3],row
    assert 'commit ' not in data('qa-events')
    note('20 s video with truncated second thumbnail did not pass: '+str(row))
    repair_case('broken-final','files/qa-fail-initial files/qa-final-no-cover',session=True)
    sys.exit(0)

if '--buffer' in sys.argv:
    previous=next(Path('qa-previous/pocket-tv/build/outputs/apk/upgradeQa').glob('*.apk'))
    for version,apk in [('1.4.0',previous),('1.7.4',QA)]:
        adb('uninstall',PKG,check=False)
        assert 'Success' in adb('install',apk)
        priv('sh','-c','mkdir -p files && touch files/qa-video-fixture')
        launch()
        until(lambda:any(n.get('text')=='Открыть YouTube' for n in screen()),25,'Home not ready')
        open_tests()
        focus('Только видеотест',['DPAD_RIGHT']*3)
        key('DPAD_CENTER')
        tap('Запустить')
        until(lambda:record().get('p')=='playing',30,'Manual playback not started')
        start=time.monotonic()
        token=record()['t']
        if apk==QA:
            time.sleep(5.2)
            screenshot('buffer-wait.png')
            time.sleep(7)
            r=record()
            assert r['p']=='playing' and r['t']==token and not r['rows'], r
            screenshot('buffer-resumed.png')
        rows=until(lambda:record().get('rows'),65,'No result after buffering')
        elapsed=time.monotonic()-start
        row=rows[0]
        note(f'{version} / local 34 s VP8 clip / 5.2 s buffer at 2.8 s: {row!r}, elapsed from player launch {elapsed:.1f} s')
        assert row[0]=='BASE' and data('qa-events').splitlines().count('try BASE')==1, data('qa-events')
        if apk==QA:
            assert row[1]=='pass' and row[2]>0 and 'сбросов 1' in row[3] and 'буферизация' in row[3], row
            assert elapsed>=26, elapsed
        else:
            assert row[1]=='stall' and 'плеера: 3' in row[3], row
    sys.exit(0)

if '--repair' in sys.argv:
    repair_case('healthy')
    repair_case('salvage','files/qa-fail-initial',session=True)
    repair_case('exhaust','files/qa-fail-initial files/qa-exhaust',session=True)
    repair_case('denied','files/qa-refused')
    repair_case('stop',off=True)
    sys.exit(0)

with tempfile.TemporaryDirectory() as temp:
    if '--store' in sys.argv:
        verify_launcher(Path(temp),'org.smarttube.stable','LEANBACK_LAUNCHER',store=True)
        sys.exit(0)
    verify_launcher(Path(temp),'org.smarttube.stable','LEANBACK_LAUNCHER')
    verify_launcher(Path(temp),'org.smarttube.beta','LAUNCHER')
    verify_launcher(Path(temp),'com.teamsmart.videomanager.tv','LEANBACK_LAUNCHER')
verify_direct(True)
verify_direct(False)
adb('uninstall',PKG,check=False)
assert 'Success' in adb('install',QA)
priv('sh','-c','mkdir -p files && touch files/qa-video-fixture files/qa-hold-commit')
launch()
until(lambda: any(n.get('text') == 'Открыть YouTube' for n in screen()), 20, 'Home not ready')
screenshot('home-first-open.png')
open_tests();tap('Подбор: YouTube');tap('Начать подбор')
until(lambda:record().get('p')=='playing' and record().get('clip')==1,45,'Reserve clip did not start')
until(lambda: any(n.get('text', '').startswith('Воспроизведение  ') for n in screen()), 30, 'Playback counter missing')
screenshot('video-visible-qa.png')
until(lambda:record().get('p')=='commit',240,'No winner reached the module')
pending = record()
names = set(pending['q']) | {'BASE'}
winner = pending['o']
passed_names = {row[0] for row in pending['rows'] if row[1] == 'pass'}
assert winner in passed_names, pending

def lower_rows_visible(titles):
    visible = {t.partition('·')[0].strip() for t in titles}
    return winner not in visible and bool(visible - passed_names)

def scroll_below_winner():
    for _ in range(len(names) + 4):
        key('DPAD_DOWN')
        titles = visible_strategy_titles(names)
        if lower_rows_visible(titles):
            return
    raise AssertionError('Remote did not scroll past the winner: ' + repr(titles))

def open_focused_strategy():
    key('DPAD_CENTER')
    def dialog_title():
        return next((n.get('text') for n in screen()
                     if n.get('resource-id', '').endswith('/alertTitle') and n.get('text') in names), None)
    return until(dialog_title, 10, 'OK did not open the focused strategy')

try:
    key('DPAD_LEFT')
    focus('Подбор', [])
    key('DPAD_RIGHT')
    scroll_below_winner()
finally:
    priv('rm', '-f', 'files/qa-hold-commit')
until(lambda:record().get('p') in ('done','stopped','recover','paused'),105,'No terminal state')
v=record();events=data('qa-events')
passes=[x for x in v['rows'] if x[1]=='pass']
best=min(passes,key=lambda x:(x[5]>0,x[4],x[5]))[0]
assert 'final=true invalid=false' in data('qa-covers') and v['confirmClip']==-1, v
assert v['webOnly'] and not v['nativeTv'],v
assert v['p']=='done' and v['win']==best and data('qa-selection')==best,(v,events)
assert [x[0] for x in passes]==['B-slow','C-mid','E','F-late','G-reserve'] and len(v['rows'])==8,(v,events)
assert events.splitlines()[-2:]==['try H-last','commit '+best],events
assert any(row[:2]==['D','player_error'] for row in v['rows']),v
assert v['clip']==1 and '101' in v['firstClipError'] and events.count('try B-slow')==2,(v,events)
note('Three passes in the first five. Candidates six and seven also passed, then candidate eight was tried before committing the fastest of five. '+str(v['rows']))
def winner_at_top():
    titles = visible_strategy_titles(names)
    return (titles and titles[0].partition('·')[0].strip() == best
            and 'ЛУЧШАЯ ПО ВИДЕО' in titles[0] and 'ВЫБРАНА' in titles[0])
until(winner_at_top,20,'Winner not visible as the first selected result')
screenshot('video-results-qa.png')
assert open_focused_strategy() == best, 'OK did not open the winner'
key('BACK')
scroll_below_winner()
manual_choice = open_focused_strategy()
assert manual_choice != best, manual_choice
key('BACK')
key('HOME')
sh('am','start','-W','--activity-single-top','-n',PKG+'/.MainActivity')
until(lambda: lower_rows_visible(visible_strategy_titles(names)), 15, 'Status refresh lost the manual scroll position')
assert open_focused_strategy() == manual_choice, 'Status refresh moved the remote focus'
key('BACK')
note('Winner revealed at the top after a scrolled commit. Remote OK opened it; manual scrolling survived foreground refresh.')
sh('am','force-stop',PKG);launch()
until(lambda: any(n.get('text') == 'Открыть YouTube' for n in screen()), 20, 'Ready state not restored on Home')
screenshot('home-video-passed.png')
open_tests()
assert record()['win']==best
tap('Только видеотест');tap('Запустить')
until(lambda:(lambda r:r.get('p')=='playing' and r.get('clip')==1)(record()),45,'Saved ranking not reusable')
time.sleep(2);sh('input','keyevent','KEYCODE_HOME')
until(lambda:record().get('p')=='paused',15,'Leaving visible player failed to restore')
assert data('qa-selection')==best and data('qa-live')==best and data('qa-events').splitlines().count('network')==1
note('Saved video ranking survived process restart. Home during a retest restored the previous winner without a second network scan.')
priv('touch','files/qa-second-group')
launch();open_tests();tap('Подбор: YouTube');tap('Продолжить видеотест')
until(lambda:record().get('p') in ('playing','switch','ready'),35,'Could not resume next group')
until(lambda:record().get('p') in ('done','stopped','recover','paused'),95,'Second group never finished')
v=record()
assert v['p']=='stopped' and not v['win'] and len(v['rows'])==8 and data('qa-live')==data('qa-selection')==best,v
assert [row[0] for row in v['rows'] if row[1]=='pass']==['G-reserve'],v
assert 'вручную' in v['msg'] and data('qa-events').splitlines().count('network')==1,v
assert [line for line in data('qa-events').splitlines() if line.startswith('commit ')]==['commit '+best]
note('One pass across eight candidates. No second commit, previous winner restored, manual result retained, no network rerun.')
# Upstream YouTube is outside CI control. Do not silently substitute local media
# or label a blocked embed, timeout or rate limit as a successful real playback.
sh('am','force-stop',PKG); priv('touch','files/qa-real-player')
launch();open_tests();tap('Только видеотест');tap('Запустить')
until(lambda:record().get('p') in ('playing','switch'),30,'Shipping player not started')
until(lambda:record().get('p') in ('done','stopped','recover','paused'),180,'Shipping player did not return')
live=record()
assert live.get('p') in ('done','stopped','paused'),live
note('Actual YouTube IFrame, no Magisk or Russian ISP on this AOSP emulator: '+str({k:live.get(k) for k in ['p','msg','rows','win','clip','firstClipError']}))
adb('uninstall',PKG)
