"""Recorre la app con el servidor encendido. ui.py <serial> <prefijo> <nombre servidor> <inicio> <fin>"""
import subprocess, sys, re, time, os, html
sys.stdout.reconfigure(encoding='utf8')
ser, pre, name, a, b = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5])
ADB = os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe'); S = os.path.dirname(os.path.abspath(__file__)); out = os.path.join(S, 'salida', 'capturas'); os.makedirs(out, exist_ok=True)
def sh(c, **k): return subprocess.run([ADB, '-s', ser, 'shell', c], capture_output=True, text=True, encoding='utf8', errors='replace', **k).stdout
def dump():
    for _ in range(4):
        x = subprocess.run([ADB, '-s', ser, 'exec-out', 'uiautomator dump /dev/tty'], capture_output=True).stdout.decode('utf8', 'replace')
        if '<hierarchy' in x: return [(html.unescape(m[0]), m[1], tuple(map(int, m[2:]))) for m in re.findall(r'text="([^"]*)"[^>]*?resource-id="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)]
        time.sleep(.4)
    return []
def tap(b): sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}')
def find(t, nodes=None, exact=True):
    for n in nodes or dump():
        if (n[0] == t) if exact else (t in n[0]): return n[2]
def shot(n):
    d = subprocess.run([ADB, '-s', ser, 'exec-out', 'screencap -p'], capture_output=True).stdout; open(os.path.join(out, f'{pre}-{n}.png'), 'wb').write(d)
def alive(): return bool(sh('pidof dev.jowy05.jscraft').strip())
W, H = map(int, re.findall(r'(\d+)x(\d+)', sh('wm size'))[-1])
PAGES = ['Mundo','Acceso','Conexión','Salón de la Fama','Waypoints','Barra superior (BossBar)','Histórico 24h / 7d','Mantenimiento y Pánico','Test de salud','Alertas del móvil','Panel web local','Rendimiento','Detector de lag','Gasto eléctrico','Pregenerar mundo','Tareas programadas','Reglas','Copias y migración','Almacenamiento','Datapacks','Pack de recursos','Modo kiosco']
sh('logcat -c'); sh('am force-stop dev.jowy05.jscraft'); sh('am start -n dev.jowy05.jscraft/.ui.MainActivity'); time.sleep(1.5)
for _ in range(6):
    p = find(name)
    if p: break
    sh(f'input swipe {W//2} {int(H*.75)} {W//2} {int(H*.4)} 250')
shot('00-inicio'); tap(p); time.sleep(.8)
n = dump(); s = find('Iniciar servidor', n)
if s: tap(s); time.sleep(1)
n = dump(); perm = find('Allow', n) or find('Permitir', n)
if perm: print('pide permiso de notificaciones'); shot('01-permiso'); tap(perm)
for _ in range(20):
    if find('En línea', exact=True): break
    time.sleep(.5)
print('en línea:', bool(find('En línea')))
def settings(): 
    p = find('Ajustes')
    if p: tap(p); time.sleep(.3)
for i, pg in enumerate(PAGES):
    if not (a <= i < b): continue
    settings(); sh(f'input swipe {W//2} {int(H*.35)} {W//2} {int(H*.95)} 80')
    p = None
    for _ in range(16):
        p = find(pg)
        if p and p[3] < H*.93: break
        sh(f'input swipe {W//2} {int(H*.75)} {W//2} {int(H*.6)} 300'); time.sleep(.35)
    if not p: print('NO ENCONTRADA', pg); continue
    tap(p); time.sleep(1.4); shot(f'{i+2:02d}-{pg[:9].replace("/","")}'); ok = alive(); print(('ok ' if ok else 'CIERRE ') + pg, flush=True)
    sh('input keyevent 4'); time.sleep(.3)
print('crashes:', sh("logcat -d -b crash | grep -c 'FATAL EXCEPTION'").strip())
