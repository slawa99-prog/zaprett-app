"""Confirm passive replacement on AOSP before deliberately opening the QA build."""
import os
from pathlib import Path
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = 'com.slawa99.pockettv'
PREVIOUS = next(Path('qa-previous/pocket-tv/build/outputs/apk/debug').glob('*.apk'))
CURRENT = next(Path('pocket-tv/build/outputs/apk/debug').glob('*.apk'))
QA = next(Path('pocket-tv/build/outputs/apk/upgradeQa').glob('*.apk'))
REPORT = Path('pocket-tv/build/reports/native/apk-upgrade.txt')
REPORT.parent.mkdir(parents=True, exist_ok=True)


def adb(*args, check=True):
    return subprocess.run(['adb', *map(str, args)], text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, check=check, timeout=75).stdout


def shell(*args, check=True):
    return adb('shell', shlex.join(args), check=check)


def priv(*args, check=True):
    return shell('run-as', PKG, *args, check=check)


def prefs():
    try:
        return {e.get('name'): e.get('value', e.text or '') for e in
                ET.fromstring(priv('cat', 'shared_prefs/friendly.xml', check=False))}
    except ET.ParseError:
        return {}


def note(msg):
    print(msg, flush=True)
    with REPORT.open('a') as f:
        print(msg, file=f)


def old_install():
    adb('uninstall', PKG, check=False)
    assert 'Success' in adb('install', PREVIOUS)
    assert 'versionCode=29 ' in shell('dumpsys', 'package', PKG)
    shell('am', 'start', '-W', '-n', PKG+'/.MainActivity')
    shell('input', 'keyevent', 'KEYCODE_HOME')
    shell('am', 'kill', PKG)  # force-stop would intentionally suppress background work.
    priv('sh', '-c', 'mkdir -p files; echo 2alt4 > files/qa-selected; echo off > files/qa-mode; : > files/qa-upgrade-events')


def starts():
    # Event log includes short-lived process starts missed by pidof polling.
    output = adb('logcat', '-b', 'events', '-d', '-v', 'threadtime', '-s', 'am_proc_start:I')
    return {line for line in output.splitlines() if ',' + PKG in line}


def replaced(apk):
    aapt = sorted((Path(os.environ['ANDROID_HOME'])/'build-tools').glob('*/aapt'))[-1]
    manifest = subprocess.check_output([aapt,'dump','xmltree',apk,'AndroidManifest.xml'], text=True)
    for token in ('PocketReplacedReceiver', 'MY_PACKAGE_REPLACED', 'FastStartJob', 'RECEIVE_BOOT_COMPLETED'):
        assert token not in manifest, token
    before = prefs()
    known = starts()
    assert 'Success' in adb('install', '-r', apk)
    assert 'versionCode=30 ' in shell('dumpsys', 'package', PKG)
    for _ in range(10):
        time.sleep(1)
        assert not shell('pidof', PKG, PKG+':videoprobe', check=False).strip(), 'Unexpected SV Pocket process'
    launched = starts() - known
    assert not launched, launched
    resumed = [x for x in shell('dumpsys', 'activity', 'activities').splitlines()
               if 'mResumedActivity' in x or 'topResumedActivity' in x]
    assert resumed and PKG not in '\n'.join(resumed), resumed
    assert priv('cat', 'files/qa-selected').strip() == '2alt4'
    assert priv('cat', 'files/qa-mode').strip() == 'off'
    assert not priv('cat', 'files/qa-upgrade-events').strip()
    assert prefs() == before, (before,prefs())


REPORT.write_text('')
old_install()
replaced(CURRENT)
note('Shipped 1.4.5 → 1.5.0 replacement. No receiver, job service, boot permission, process start or foreground launch. Data retained.')
old_install()
replaced(QA)
note('QA 1.4.5 → 1.5.0 replacement. No process or module queries while closed. Fast start remained off and 2alt4 unchanged.')
shell('am', 'start', '-W', '-n', PKG+'/.MainActivity')
deadline = time.monotonic() + 30
while time.monotonic() < deadline:
    if prefs().get('fast_start_foreground') == 'При открытом SV Pocket — включён':
        break
    time.sleep(.5)
else:
    raise AssertionError((prefs(),priv('cat','files/qa-upgrade-events')))
events = priv('cat','files/qa-upgrade-events').splitlines()
assert events[:3] == ['process','inspect off','fast'] and events.count('fast') == 1, events
assert not any(e.startswith('unexpected') for e in events), events
assert priv('cat', 'files/qa-selected').strip() == '2alt4'
assert priv('cat', 'files/qa-mode').strip() == 'on'
note('Explicit UI launch, normal status read, boot-enabled module with fast start off. Foreground reconciliation enabled it once. '+str(events))
adb('uninstall', PKG)
