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
def record():
    raw=priv('cat','shared_prefs/video_tournament.xml',check=False)
    try:
        return json.loads(ET.fromstring(raw).find("string[@name='run']").text)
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
    focus('SmartTube',['DPAD_DOWN','DPAD_DOWN'])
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
until(lambda:record().get('p') in ('done','stopped','recover','paused'),30,'No terminal state')
v=record();events=data('qa-events')
passes=[x for x in v['rows'] if x[1]=='pass']
best=min(passes,key=lambda x:x[2])[0]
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
