"""One real cross-task launch on an empty Android 14 emulator, no Google account.

Only the external package, Pocket module, two JPEGs, and Magisk transport are
fixtures. The Android media session, activity stack, probe, timers, SurfaceView,
and return path run on the device. Exercise a separate controlled clock when
the emulator compositor does not expose per-layer presentation timestamps.
"""
import hashlib
import json
import os
import re
import secrets
import shlex
import socketserver
import subprocess
import tempfile
import textwrap
import threading
import time
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

SV = 'com.slawa99.pockettv'
TV = 'com.google.android.youtube.tv'
ROOT = Path('pocket-tv')
FIXTURE = ROOT / 'tests/tvfixture'
OUT = ROOT / 'build/reports/native'
SHOTS = ROOT / 'screenshots'
REPORT = OUT / 'native-tv.txt'
NONCE = secrets.token_hex(16)
PORT = 'tcp:38651'


def note(value):
    print(value, flush=True)
    with REPORT.open('a') as f:
        print(value, file=f)


def adb(*args, check=True):
    return subprocess.run(['adb', *map(str, args)], text=True, capture_output=True,
                          timeout=40, check=check).stdout


def shell(*args, check=True):
    return adb('shell', shlex.join(args), check=check).strip()


def data(package, name):
    return shell('run-as', package, 'cat', 'files/' + name, check=False)


def record(name='repair'):
    raw = shell('run-as', SV, 'cat', 'shared_prefs/video_tournament.xml', check=False)
    try:
        return json.loads(ET.fromstring(raw).find(f"string[@name='{name}']").text)
    except (AttributeError, ET.ParseError, ValueError):
        return {}


def key(code):
    shell('input', 'keyevent', 'KEYCODE_' + code)
    time.sleep(.25)


def screen():
    where = '/sdcard/native-window.xml'
    shell('rm', '-f', where)
    shell('uiautomator', 'dump', where, check=False)
    try:
        return list(ET.fromstring(shell('cat', where, check=False)).iter('node'))
    except ET.ParseError:
        return []


def focus(name, keys):
    for direction in [*keys, None]:
        nodes = screen()
        if any(n.get('text', '').casefold() == name.casefold() and n.get('focused') == 'true' for n in nodes):
            return
        if direction:
            key(direction)
    raise AssertionError((name, [n.get('text') for n in nodes if n.get('text')]))


def wait(condition, why, timeout=30):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        v = condition()
        if v:
            return v
        time.sleep(.4)
    raise AssertionError(why)


def screenshot(name):
    (SHOTS / ('native-' + name + '.png')).write_bytes(
        subprocess.check_output(['adb', 'exec-out', 'screencap', '-p'], timeout=15))


def install_fixture(tmp):
    sdk = Path(os.environ['ANDROID_HOME'])
    tools = sorted(p for p in (sdk / 'build-tools').iterdir() if (p / 'aapt2').exists())[-1]
    android = sdk / 'platforms/android-36/android.jar'
    classes = tmp / 'classes'
    classes.mkdir()
    apk = tmp / 'tv.apk'
    keyfile = tmp / 'fixture.p12'
    subprocess.run(['javac', '-source', '8', '-target', '8', '-bootclasspath', android,
                    '-d', classes, FIXTURE / 'Fixture.java'], check=True)
    subprocess.run([tools / 'd8', '--lib', android, '--min-api', '28', '--output', tmp,
                    *classes.rglob('*.class')], check=True)
    subprocess.run([tools / 'aapt2', 'link', '-I', android, '--manifest', FIXTURE / 'AndroidManifest.xml',
                    '-o', tmp / 'raw.apk'], check=True)
    with zipfile.ZipFile(tmp / 'raw.apk', 'a', zipfile.ZIP_DEFLATED) as z:
        z.write(tmp / 'classes.dex', 'classes.dex')
    subprocess.run([tools / 'zipalign', '4', tmp / 'raw.apk', apk], check=True)
    subprocess.run(['keytool', '-genkeypair', '-keystore', keyfile, '-storetype', 'PKCS12',
                    '-alias', 'test', '-keyalg', 'RSA', '-validity', '2', '-dname', 'CN=QA',
                    '-storepass', 'android', '-keypass', 'android'], check=True)
    subprocess.run([tools / 'apksigner', 'sign', '--ks', keyfile, '--ks-pass', 'pass:android', apk], check=True)
    assert 'Success' in adb('install', apk)


def scripts():
    # The fixture accepts only a hash of an existing command; it never
    # executes code supplied by a socket or by an installed application.
    source = (ROOT / 'src/main/java/com/slawa99/pockettv/TvSensor.kt').read_text()
    def block(name):
        chunk = re.search('private val ' + name + r' = """(.*?)"""', source, re.S).group(1)
        return textwrap.dedent(chunk).strip().replace('§', '$')
    return {name: block('common') + '\n' + block(name) for name in ('probe', 'focus', 'check')}


def collect_frames(raw):
    # For a separate *controlled* run only, use the test SurfaceView's real
    # unlockCanvasAndPost times instead of frame stats unavailable on some AVDs.
    if not raw.startswith('F ' + TV) or not raw.endswith('E ' + TV):
        return raw
    times = [s for s in data(TV, 'frames').splitlines() if s.isdigit()][-125:]
    lines = [s for s in raw.splitlines() if s.startswith(('F ', 'S '))]
    lines.append('L SurfaceView[' + TV + '/.Fixture](BLAST)#84')
    lines.extend('0 ' + s + ' 0' for s in times)
    lines.append('E ' + TV)
    return '\n'.join(lines)


class Diagnostics(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(4)
        line = self.rfile.readline(128).decode('ascii').strip()
        if not line.startswith(NONCE + ' '):
            return
        command = line.split(' ')[1]
        match = re.fullmatch(r'focus-(\d{1,8})', command)
        if match:
            task = match.group(1)
            activities = shell('dumpsys', 'activity', 'activities')
            # Only the probe's own task is eligible for the return operation.
            if not any(SV + '/' in s and (' t' + task + '}') in s for s in activities.splitlines()):
                note('Unknown return task ' + task)
                return
            if shell('sh', files['focus']) != TV:
                note('Refusing to steal focus from another app')
                return
            note('System focus: ' + shell('am', 'task', 'focus', task))
            self.wfile.write(b'OK\n')
            return
        name = hashes.get(command)
        if not name:
            note('Unexpected diagnostic hash ' + command[:64])
            return
        raw = shell('sh', files[name], check=False)
        if name == 'probe':
            self.server.snapshots.append(raw)
            if self.server.controlled == 'series':
                # The first two launches have no player session. Delay samples on
                # the third clip past the previous 2500 ms cutoff. On clip four
                # expose a stale ring only, then use fixture-driven primary counts.
                if raw.startswith('F ' + TV) and raw.endswith('E ' + TV):
                    candidate = data(SV, 'qa-live')
                    slot = self.server.series_slots.get(candidate)
                    if slot == 3:
                        self.server.slow += 1
                        if self.server.slow in (4,8):
                            time.sleep(1.46)
                    lines = [s for s in raw.splitlines() if s.startswith(('F ', 'S '))]
                    lines.append('L SurfaceView[' + TV + '/.Fixture](BLAST)#84')
                    frames = [n for n in data(TV, 'frames').splitlines() if n.isdigit()]
                    if slot == 3:
                        lines.extend('0 ' + n + ' 0' for n in frames[-125:])
                        lines.append('T ' + shell('cat','/proc/uptime').split()[0])
                        if self.server.slow in (4,7):
                            time.sleep(1.37)
                    else:
                        lines.append('0 1000 0')
                        count = len(frames) if slot != 4 else 0
                        lines.append('H %d - - - 0' % count)
                    lines.append('E ' + TV)
                    raw = '\n'.join(lines)
            elif self.server.controlled:
                raw = collect_frames(raw)
        else:
            note(name + ' -> ' + raw[:80])
        self.wfile.write(raw.encode())


def start_case(server, name, controlled=False, frozen=False):
    for package in (SV, TV):
        assert 'Success' in shell('pm', 'clear', package)
    server.snapshots = []
    server.controlled = controlled
    note('Case ' + name + (' / controlled draw timestamps' if controlled else ' / system SurfaceFlinger clocks'))
    # Some releases will not accept an unverified https link even with
    # setPackage(). This AVD has no Play Store to perform domain verification.
    shell('pm', 'set-app-links', '--package', TV, '2', 'www.youtube.com', check=False)
    shell('run-as', SV, 'sh', '-c', 'mkdir -p files && touch files/qa-video-fixture files/qa-events files/qa-tv'
          ' && printf BASE > files/qa-live && printf BASE > files/qa-selection && printf ' + NONCE + ' > files/qa-native')
    if frozen:
        shell('run-as', TV, 'sh', '-c', 'mkdir -p files && touch files/freeze')
    shell('am', 'start', '-W', '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER',
          '-f', '0x10200000', '-n', SV + '/.MainActivity')
    wait(lambda: any(n.get('text') == 'Открыть YouTube' for n in screen()), 'No home')
    key('DPAD_LEFT')
    key('DPAD_RIGHT')
    focus('Исправить YouTube', ['DPAD_DOWN'])
    key('DPAD_CENTER')
    focus('Начать проверку', ['TAB'] * 9)
    key('DPAD_CENTER')
    wait(lambda: ' first' in data(TV, 'events'), 'No video deep-link launch', 40)
    events = data(TV, 'events')
    assert ' launch aqz-KE-bpKQ ' in events and 'paused' not in events, events
    wait(lambda: shell('sh', files['focus']) == TV, 'TV player not in foreground', 5)
    wait(lambda: any('S metadata' in r and 'Big Buck Bunny' in r and 'S state=PlaybackState' in r
                     for r in server.snapshots), 'No live MediaSession metadata for the fixture', 12)
    screenshot(name + '-player')
    if name == 'system':
        # The test TV has no su. Exercise the exact read loop with the
        # emulator shell as well as running the single-read compatibility path.
        source = (ROOT / 'src/main/java/com/slawa99/pockettv/TvPoller.kt').read_text()
        template = re.search(r'val script get\(\) = """(.*?)"""',source,re.S).group(1)
        marker = re.search(r'const val MARK = "([^"]+)"',source).group(1)
        body = textwrap.dedent(template).strip().replace('§','$')
        body = body.replace('__PROBE__',scripts()['probe']).replace('__END__',marker)
        raw = shell('sh','-c', "printf 'sample\\nsample\\nstop\\nsample\\n' | sh -c " + shlex.quote(body))
        pieces = raw.split(marker)
        assert len(pieces)==3 and not pieces[-1].strip()
        assert all(r.strip().startswith('F '+TV) and r.strip().endswith('E '+TV) and
                   'S state=PlaybackState' in r for r in pieces[:2])
        note('Fixed Android shell reader returned two separate samples and stopped on unexpected input.')


def result():
    wait(lambda: record().get('p') in ('done', 'paused', 'stopped'), 'No outcome', 125)
    value = record()
    note('Receipt ' + repr(value))
    note('Fixture events ' + data(TV, 'events'))
    assert data(SV, 'qa-live') == data(SV, 'qa-selection') == 'BASE'
    assert not data(SV, 'qa-events'), data(SV, 'qa-events')
    return value


def healthy(server, controlled=False):
    name = 'draw' if controlled else 'system'
    start_case(server, name, controlled)
    value = result()
    (OUT / (name + '-samples.txt')).write_text('\n---\n'.join(server.snapshots))
    wait(lambda: shell('sh', files['focus']) == SV, 'No automatic return')
    screenshot(name + '-outcome')
    if not controlled and value.get('webOnly'):
        assert not value.get('nativeTv') and value.get('tvNote') and value['p'] == 'done'
        note('Emulator did not confirm presentation. Separate web fallback was labelled explicitly.')
        return False
    assert value['p'] == 'done' and value['nativeTv'] and not value.get('webOnly')
    assert value['win'] == 'BASE' and value['observeOnly']
    assert len(value['rows']) == 1 and value['rows'][0][:2] == ['BASE', 'pass']
    assert 'invalid=false' in data(SV, 'qa-covers')
    events = data(TV, 'events')
    first = int(re.search(r'(\d+) first', events).group(1))
    pause = int(re.search(r'(\d+) paused', events).group(1))
    assert pause - first >= 20_000, events
    note('Automatic return after %.1f s. Native observation passed. Strategy unchanged.' % ((pause - first) / 1000))
    return True


def frozen_video(server):
    start_case(server, 'frozen', controlled=True, frozen=True)
    value = result()
    assert value['p'] in ('paused', 'stopped') and not value.get('win')
    assert not value.get('webOnly') and not value['rows']
    assert len(data(TV, 'frames').splitlines()) == 2
    assert not data(SV, 'qa-covers').startswith('clip=')
    wait(lambda: shell('sh', files['focus']) == SV, 'No return from frozen picture')
    positions = {int(p) for r in server.snapshots for p in re.findall(r'\bposition=(\d+)', r)}
    assert positions and max(positions) - min(positions) > 5000, positions
    note('PLAYING with advancing position but frozen frames did not score or cause a switch.')


def cancelled(server):
    start_case(server, 'home', controlled=True, frozen=True)
    time.sleep(2)
    assert record().get('p') == 'playing'
    key('HOME')
    value = result()
    assert value['p'] in ('paused', 'stopped') and not value.get('win') and not value['rows']
    assert not data(SV, 'qa-covers').startswith('clip=')
    time.sleep(2)
    assert shell('sh', files['focus']) not in (SV, TV)
    note('Home cancelled the external test without switching the strategy or stealing focus.')


def check_wait_banner():
    nodes = screen()
    texts = [n.get('text','') for n in nodes]
    assert any('Идёт видеотест' in t and 'ALT008' in t for t in texts), texts
    assert any('Подождите' in t for t in texts) and any('4 из 5' in t for t in texts), texts
    assert any(t == 'Прошло' for t in texts), texts
    assert any(t == 'Остановить' for t in texts), texts
    screenshot('waiting')
    # Recording is optional on emulator images without an AVC encoder.
    remote = '/data/local/tmp/sv-waiting.mp4'
    try:
        adb('shell','screenrecord','--time-limit','6','--bit-rate','6500000',remote,check=False)
        adb('pull',remote,OUT/'sv-waiting.mp4',check=False)
    except subprocess.TimeoutExpired:
        note('Emulator recorder timeout')
    finally:
        shell('rm','-f',remote,check=False)
    time.sleep(1.2)
    after = [n.get('text','') for n in screen()]
    def clock(labels):
        # The header clock can also read 00:xx. Match the elapsed field by position.
        index = labels.index('Прошло') + 1
        return labels[index] if re.fullmatch(r'\d+:\d\d',labels[index]) else None
    assert clock(texts) and clock(after) and clock(texts)!=clock(after), (texts,after)
    assert any('4 из 5' in t for t in after)
    screenshot('waiting-later')
    note('Wait banner / 4 of 5 / timer ' + clock(texts) + ' to ' + clock(after))


def series(server):
    # 300/300: two missing starts, slow presentation reads on the third,
    # no usable clock on the fourth, then five passes in total and recheck.
    for package in (SV, TV):
        assert 'Success' in shell('pm', 'clear', package)
    server.snapshots = []
    server.series_slots = {}
    server.controlled = 'series'
    server.slow = 0
    note('Series / 300 results, two missing sessions, delayed frames, stale SF and primary output counters')
    shell('run-as', TV, 'sh', '-c', 'mkdir -p files && touch files/no-session-first-two')
    shell('pm', 'set-app-links', '--package', TV, '2', 'www.youtube.com', check=False)
    shell('run-as', SV, 'sh', '-c', 'mkdir -p files && touch files/qa-video-fixture files/qa-events files/qa-tv files/qa-native-series files/qa-wait-banner'
          ' && printf 2alt4 > files/qa-live && printf 2alt4 > files/qa-selection && printf ' + NONCE + ' > files/qa-native')
    shell('am', 'start', '-W', '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER',
          '-f', '0x10200000', '-n', SV + '/.MainActivity')
    wait(lambda: any(n.get('text') == 'Открыть YouTube' for n in screen()), 'No home')
    key('DPAD_LEFT')
    focus('Подбор',['DPAD_DOWN']*3+['DPAD_UP']*3)
    key('DPAD_CENTER')
    focus('Только видеотест',['DPAD_RIGHT']*3)
    assert any('300/300' in n.get('text','') for n in screen())
    key('DPAD_CENTER')
    focus('Запустить',['TAB']*9)
    key('DPAD_CENTER')
    def current():
        return record('run')
    wait(lambda: current().get('rows'),  'No rows after first measurement', 70)
    head = current()
    note('After first clip ' + repr(head['rows']))
    assert head['rows'][0][:2] == ['alt1','no_start'] and head['nativeTv'] and not head['webOnly'], head
    assert head['orig']=='2alt4' and len(head['q'])==300 and head['direct']=='qa-saved-300'
    # The current choice goes first among tied scores. Inject delays at
    # positions 3 and 4 even if the remaining names rotate in a future run.
    assert head['q'][:4] == ['alt1','2alt4','2alt2','2alt3'], head['q'][:5]
    server.series_slots = {candidate: i for i,candidate in enumerate(head['q'],1)}
    assert data(SV,'qa-selection')=='2alt4'
    scale = shell('settings','get','global','animator_duration_scale')
    try:
        shell('settings','put','global','animator_duration_scale','1')
        wait(lambda: current().get('o') == 'ALT008' or current().get('p') in ['stopped','paused','done','recover'],
             'No transition after 4 passes', 320)
        time.sleep(1)
        check_wait_banner()
    finally:
        shell('run-as',SV,'rm','-f','files/qa-wait-banner')
        if scale in ('null',''):
            shell('settings','delete','global','animator_duration_scale')
        else:
            shell('settings','put','global','animator_duration_scale',scale)
    wait(lambda: current().get('p') in ['stopped','paused','done','recover'], 'Ranking stalled', 170)
    value = current()
    events = data(TV, 'events')
    note('Native series events ' + events)
    note('Native series rows ' + repr(value['rows']))
    assert value['p']=='done' and value['nativeTv'] and not value['webOnly'], value
    passed = [r for r in value['rows'] if r[1]=='pass']
    assert len(passed)==5 and len(value['rows'])==10, value
    assert [r[:2] for r in value['rows'][:4]] == [
        ['alt1','no_start'],['2alt4','no_start'],['2alt2','pass'],['2alt3','unmeasured']]
    third = passed[0][3]
    assert ' · SF · ' in third and '20 с' in third and server.slow >= 8
    assert int(re.search(r'шаг (\d+)',third).group(1)) > 2500
    assert int(re.search(r'ответ (\d+)',third).group(1)) >= 1200
    assert all('AM-VC' in row[3] for row in passed[1:])
    assert value['win']==min(passed,key=lambda r:(r[5]>0,r[4],r[5]))[0]
    assert data(SV,'qa-live')==data(SV,'qa-selection')==value['win']
    assert events.count(' launch aqz-KE-bpKQ ')==8 and events.count(' launch M7lc1UVf-VE ')==1
    assert 'clip=1 final=true invalid=false' in data(SV,'qa-covers')
    assert 'network' not in data(SV,'qa-events')
    begins = [int(x) for x in re.findall(r'(\d+) first',events)]
    ends = [int(x) for x in re.findall(r'(\d+) paused',events)]
    starts = [int(x) for x in re.findall(r'(\d+) launch',events)]
    assert len(starts)==len(ends)==9 and len(begins)==7
    assert all(y-x>=34000 for x,y in zip(starts[:2],ends[:2]))
    assert all(y-x>=20000 for x,y in zip(begins,ends[2:]))
    wait(lambda: any('ЛУЧШАЯ ПО ВИДЕО' in n.get('text','') and 'ВЫБРАНА' in n.get('text','') for n in screen()), 'No winner')
    assert int(value.get('recheckStartMs',-1)) >= 0 and not value.get('tvNote'), value
    assert not any(n.get('text','')=='Прошло' for n in screen())
    screenshot('series-done')
    note('External player: two missing sessions, third video confirmed despite slow reads, fourth without score; five passes and successful second clip, no new network scan.')


def run():
    assert shell('getprop', 'ro.kernel.qemu') == '1' or shell('getprop', 'ro.boot.qemu') == '1'
    assert shell('getprop', 'ro.build.version.sdk') == '34'
    for pkg in (SV, TV):
        assert 'package:' not in shell('pm', 'path', pkg, check=False), 'Use a fresh AOSP emulator'
    OUT.mkdir(parents=True, exist_ok=True)
    SHOTS.mkdir(parents=True, exist_ok=True)
    REPORT.write_text('')
    shell('settings', 'put', 'system', 'accelerometer_rotation', '0')
    shell('settings', 'put', 'system', 'user_rotation', '0')
    shell('wm', 'size', '1920x1080')
    shell('wm', 'density', '320')
    with tempfile.TemporaryDirectory() as work:
        tmp = Path(work)
        install_fixture(tmp)
        for name, script in scripts().items():
            target = tmp / name
            target.write_text(script + '\n')
            hashes[hashlib.sha256(script.encode()).hexdigest()] = name
            files[name] = '/data/local/tmp/svp-native-' + name
            adb('push', target, files[name])
    assert 'Success' in adb('install', next((ROOT / 'build/outputs/apk/upgradeQa').glob('*.apk')))
    with socketserver.ThreadingTCPServer(('127.0.0.1', 0), Diagnostics) as server:
        server.daemon_threads = True
        threading.Thread(target=server.serve_forever, daemon=True).start()
        adb('reverse', PORT, 'tcp:' + str(server.server_address[1]))
        adb('logcat', '-c')
        try:
            if not healthy(server):
                assert healthy(server, controlled=True)
            frozen_video(server)
            cancelled(server)
            series(server)
        except Exception:
            note('Last state ' + repr(record()) + ' ranking ' + repr(record('run')) + ' TV ' + data(TV, 'events'))
            screenshot('failure')
            (OUT / 'failed-samples.txt').write_text('\n---\n'.join(server.snapshots))
            for service in ('activity activities', 'media_session', 'SurfaceFlinger --list'):
                (OUT / (service.split()[0] + '.txt')).write_text(shell('dumpsys', *service.split(), check=False))
            raise
        finally:
            (OUT / 'native-logcat.txt').write_text(adb('logcat', '-d', '-t', '700', check=False))
            adb('reverse', '--remove', PORT, check=False)
            server.shutdown()


files, hashes = {}, {}
if __name__ == '__main__':
    run()
