"""Gasto y ping del servidor con la pantalla apagada, con la app en marcha normal (sin instrumentación).
Uso: reposo.py <serial> [segundos] [bots] [on: pantalla encendida con la app delante]      Antes: drive.py <serial> reposo 120
Apaga la pantalla del móvil. El ping va directo por el Wi-Fi: el PC y el móvil tienen que estar en la misma red."""
import os, re, socket, struct, subprocess, sys, time, json
sys.stdout.reconfigure(encoding='utf8')
serial = sys.argv[1]; secs = int(sys.argv[2]) if len(sys.argv) > 2 else 60; bots = int(sys.argv[3]) if len(sys.argv) > 3 else 0
ON = 'on' in sys.argv[4:]
AQUI = os.path.dirname(os.path.abspath(__file__)); REPO = os.path.dirname(os.path.dirname(AQUI))
ADB = os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe')
BOT = os.path.join(REPO, 'native', 'emulador', 'loadbot.exe')
APP = 'dev.jowy05.jscraft'
def sh(c, t=25):
    try: return subprocess.run([ADB, '-s', serial, 'shell', c], capture_output=True, text=True, encoding='utf8', errors='replace', timeout=t).stdout.strip()
    except subprocess.TimeoutExpired: return ''
ip = re.search(r'inet (\d+\.\d+\.\d+\.\d+)', sh('ip -4 addr show wlan0')).group(1)
def pids():
    a = sh(f'pidof {APP}').split(); e = sh('pidof libsoulshale.so').split()
    return (a[0] if a else None), (e[0] if e else None)
def cpu(pid):
    f = sh(f'run-as {APP} cat /proc/{pid}/stat').rsplit(') ', 1)[-1].split()
    return (int(f[11]) + int(f[12])) * 10 if len(f) > 12 else None
def cambios(pid):  # despertares de todos los hilos
    return sum(int(x) for x in re.findall(r'\d+', sh(f"run-as {APP} sh -c 'cat /proc/{pid}/task/*/status' | grep ^voluntary | cut -f2")))
def leer(s, n):
    b = b''
    while len(b) < n:
        x = s.recv(n - len(b))
        if not x: raise OSError('cortado')
        b += x
    return b
def ping():
    """Estado y ping de Minecraft: (ms del ping, jugadores)."""
    with socket.create_connection((ip, 25565), 5) as s:
        s.settimeout(5); s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        def vi(n):
            o = b''
            while True:
                b = n & 127; n >>= 7; o += bytes([b | (128 if n else 0)])
                if not n: return o
        def rv():
            n = i = 0
            while True:
                b = leer(s, 1)[0]; n |= (b & 127) << (7 * i); i += 1
                if not b & 128: return n
        h = ip.encode(); d = vi(0) + vi(0) + vi(len(h)) + h + struct.pack('>H', 25565) + vi(1)
        s.sendall(vi(len(d)) + d + b'\x01\x00'); js = leer(s, rv())
        t = time.perf_counter(); s.sendall(b'\x09\x01' + struct.pack('>q', 1)); leer(s, rv())
        ms = (time.perf_counter() - t) * 1000
        return ms, json.loads(js[js.index(b'{'):]).get('players', {}).get('online')
def pct(v, p): v = sorted(v); return v[min(len(v) - 1, int(len(v) * p))] if v else float('nan')

app, eng = pids()
if not eng:
    sh(f'am start -n {APP}/.ui.MainActivity')
    for _ in range(60):
        time.sleep(1); app, eng = pids()
        if eng: break
    time.sleep(8)
if not eng: sys.exit('El servidor no ha arrancado')
if ON: sh('input keyevent 224'); sh(f'am start -n {APP}/.ui.MainActivity')
else: sh('input keyevent 3'); time.sleep(1); sh('input keyevent 223')
time.sleep(3)
b = None
if bots:
    b = subprocess.Popen([BOT, '--host', ip, '--port', '25565', '--movement', 'random', '--view-distance', '12'], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    b.stdin.write(f'target {bots}\n'); b.stdin.flush()
    import threading; threading.Thread(target=lambda: [None for _ in b.stdout], daemon=True).start()
print('pantalla:', sh('dumpsys power | grep -m1 mWakefulness='), '· motor:', sh(f'run-as {APP} cat /proc/{eng}/cpuset'), '· app oom:', sh(f'run-as {APP} cat /proc/{app}/oom_score_adj'))
print('Wi-Fi:', ' · '.join(l.strip() for l in sh("dumpsys wifi | grep -E 'WifiLock\\{|mCurrentOpMode|mForceLowLatencyMode|mPowerSaveDisableRequests' | head -5").splitlines())[:500])
time.sleep(35 if bots else 75)   # sin nadie, el motor se duerme al cabo de un rato
a0, e0, wa0, we0, t0 = cpu(app), cpu(eng), cambios(app), cambios(eng), time.time()
time.sleep(secs)
a1, e1, wa1, we1, dt = cpu(app), cpu(eng), cambios(app), cambios(eng), time.time() - t0
print(f'CPU app {(a1-a0)/dt/10:.2f} % · motor {(e1-e0)/dt/10:.2f} % · despertares/s app {(wa1-wa0)/dt:.1f} motor {(we1-we0)/dt:.1f}')
v, mal, on = [], 0, None
for _ in range(40):
    try: ms, on = ping(); v.append(ms)
    except Exception: mal += 1
    time.sleep(1)
print(f'PING mediana {pct(v,.5):.1f} · p95 {pct(v,.95):.1f} · máx {max(v or [0]):.1f} ms · fallos {mal} · jugadores {on}')
print('pantalla al acabar:', sh('dumpsys power | grep -m1 mWakefulness='))
if b: b.kill()
