"""Lanza un escenario en vivo y atiende las peticiones HOST (bots reales). Uso: drive.py <serial> <escenario> [segundos] [clave=valor ...]"""
import subprocess, sys
sys.stdout.reconfigure(encoding='utf8')
import threading, time, os, re, json
T0 = time.time()
serial, scen = sys.argv[1], sys.argv[2]
limit = int(sys.argv[3]) if len(sys.argv) > 3 else 150
extras = [x for kv in sys.argv[4:] for x in ('-e', *kv.split('=', 1))]
AQUI = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(AQUI))
SALIDA = os.path.join(AQUI, 'salida'); os.makedirs(SALIDA, exist_ok=True)
ADB = os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe')
BOT = os.path.join(REPO, 'native', 'emulador', 'loadbot.exe')
adb = [ADB, '-s', serial]
hport = 30000 + (os.getpid() % 15000)  # por debajo de los que Windows reparte solo (49152 en adelante)
subprocess.run(adb + ['logcat', '-c'])
lc = subprocess.Popen(adb + ['logcat', '-v', 'raw', '-s', 'LIVE:I', 'AndroidRuntime:E'], stdout=subprocess.PIPE, text=True, encoding='utf8', errors='replace')
# Las pruebas van en su propia APK o dentro de la app (-PpruebasDentro).
aparte = 'dev.jowy05.jscraft.test/' in subprocess.run(adb + ['shell', 'pm', 'list', 'instrumentation'], capture_output=True, text=True).stdout
ins = subprocess.Popen(adb + ['shell', 'am', 'instrument', '-w', '-e', 'scenario', scen, *extras, ('dev.jowy05.jscraft.test' if aparte else 'dev.jowy05.jscraft') + '/dev.jowy05.jscraft.live.EngineLiveRunner'], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
bot = None; chat = []; res = []; threads = []
def botreader(p):
    for l in p.stdout: chat.append(l)
def expect(name, sub):
    t = time.time() + 9
    while time.time() < t:
        if any(sub in c and '"kind"' in c for c in chat): res.append(('PASS', name, '')); print('PASS | bot ve', name, flush=True); return
        time.sleep(.2)
    print('FAIL | bot ve', name, '|', ''.join(chat[-3:])[:300], flush=True); res.append(('FAIL', name, ''))
def watchdog():
    time.sleep(limit); print('TIMEOUT', flush=True)
    subprocess.run(adb + ['shell', 'am', 'force-stop', 'dev.jowy05.jscraft']); lc.kill()
threading.Thread(target=watchdog, daemon=True).start()
started = False
for line in lc.stdout:
    line = line.rstrip()
    if line == 'BEGIN ' + scen: started = True
    if not line or not started or line.startswith('---------'): continue
    if line.startswith('HOST '):
        a = line[5:].split(' ', 1)
        if a[0] == 'bots':
            print('  (pide bots', a[1], 'por el puerto', hport, 'pid', os.getpid(), ')', flush=True)
            n, port, *mas = a[1].split()  # [visión] [movimiento] [cómo empieza el nombre]
            subprocess.run(adb + ['forward', f'tcp:{hport}', f'tcp:{port}'], stdout=subprocess.DEVNULL)
            bot = subprocess.Popen([BOT, '--host', '127.0.0.1', '--port', str(hport), '--movement', mas[1] if len(mas) > 1 else 'still', '--log-chat', '--view-distance', mas[0] if mas else '4', *(['--prefix', mas[2]] if len(mas) > 2 else [])], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf8', errors='replace')
            threading.Thread(target=botreader, args=(bot,), daemon=True).start()
            bot.stdin.write(f'target {n}\n'); bot.stdin.flush()
        elif a[0] == 'say' and bot: bot.stdin.write('say ' + a[1] + '\n'); bot.stdin.flush()
        elif a[0] == 'target' and bot: bot.stdin.write('target ' + a[1] + '\n'); bot.stdin.flush()
        elif a[0] == 'move' and bot: bot.stdin.write('movement ' + a[1] + '\n'); bot.stdin.flush()
        elif a[0] == 'adb': subprocess.run(adb + ['shell', a[1]], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        elif a[0] == 'webtest':
            port, sid = a[1].split(); wp = hport + 1
            f = subprocess.run(adb + ['forward', f'tcp:{wp}', f'tcp:{port}'], capture_output=True, text=True); print('  forward listo a los', round(time.time()-T0,1), 's', wp, f.stdout.strip(), f.stderr.strip(), flush=True)
            print('webtest a los', round(time.time()-T0), 's', flush=True); r = subprocess.run([sys.executable, '-I', os.path.join(AQUI, 'webtest.py'), str(wp), sid], capture_output=True, text=True, encoding='utf8')
            print(r.stdout + r.stderr[-1500:], flush=True)
            subprocess.run(adb + ['shell', 'run-as dev.jowy05.jscraft touch files/web_done']); subprocess.run(adb + ['forward', '--remove', f'tcp:{wp}'], stderr=subprocess.DEVNULL)
        elif a[0] == 'expect':
            n, s = a[1].split('|', 1); t = threading.Thread(target=expect, args=(n, s)); t.start(); threads.append(t)
        elif a[0] == 'stopbots' and bot:
            try: bot.stdin.write('quit\n'); bot.stdin.flush(); bot.wait(5)
            except Exception: bot.kill()
        continue
    print(line, flush=True)
    if line.startswith('END ' + scen) or 'FATAL EXCEPTION' in line:
        if 'FATAL' in line: time.sleep(1.5)
        break
for t in threads: t.join()
if bot and bot.poll() is None: bot.kill()
lc.kill(); subprocess.run(adb + ['forward', '--remove', f'tcp:{hport}'], stderr=subprocess.DEVNULL)
open(os.path.join(SALIDA, f'chat-{serial}-{scen}.log'), 'w', encoding='utf8').write(''.join(chat))
