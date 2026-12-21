"""Restart check on disposable Parallax34. Requires a blank start tab."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.check_output(['adb','-s','emulator-5560',*args],text=True)


def shell(*args):
    return adb('shell',*args)


def find(name):
    for _ in range(4):
        raw = adb('exec-out','uiautomator','dump','/dev/tty')
        if '</hierarchy>' not in raw:
            continue
        tree = ET.fromstring(raw.split('</hierarchy>')[0]+'</hierarchy>')
        for node in tree.iter('node'):
            if name in (node.get('text'),node.get('content-desc')):
                return node
    raise RuntimeError('Missing '+name)


def tap(name):
    x,y,r,b=map(int,re.findall(r'\d+',find(name).get('bounds')))
    shell('input','tap',str((x+r)//2),str((y+b)//2))
    time.sleep(.5)


def launch():
    shell('am','start','-W','-n','dev.parallax.browser/.MainActivity')
    time.sleep(2)


assert adb('emu','avd','name').splitlines()[0]=='Parallax34'
launch()
tap('Search or enter address')
shell('input','text','example.org')
shell('input','keyevent','66')
time.sleep(4)
if 'Add to Bookmarks' in adb('exec-out','uiautomator','dump','/dev/tty'):
    shell('input','keyevent','4')
find('example.org')
tap('Page actions')
def find_bookmark(action):
    try:
        return find(action)
    except RuntimeError:
        x,y,r,b=map(int,re.findall(r'\d+',find('Find in page').get('bounds')))
        shell('input','swipe',str((x+r)//2),str((y+b)//2),str((x+r)//2),str(max(0,y-500)),'330')
        return find(action)

find_bookmark('Add to Bookmarks')
tap('Add to Bookmarks')
shell('am','force-stop','dev.parallax.browser')
try:
    shell('cmd','connectivity','airplane-mode','enable')
    assert 'enabled' in shell('cmd','connectivity','airplane-mode')
    launch()
    find('example.org')
    tap('Page actions')
    find_bookmark('Remove from Bookmarks')
    tap('Remove from Bookmarks')
    tap('Page actions')
    find_bookmark('Add to Bookmarks')
    shell('input','keyevent','4')
    print('Offline tab and bookmark restored. Removal verified.')
finally:
    shell('cmd','connectivity','airplane-mode','disable')
