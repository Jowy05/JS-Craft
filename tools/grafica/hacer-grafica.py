"""Hace la gráfica de cuánta gente aguanta cada aparato, a partir de un archivo de datos.

    python tools/grafica/hacer-grafica.py                         con datos.json: docs/img/limites.png y tools/grafica/limites.html
    python tools/grafica/hacer-grafica.py mis-datos.json carpeta  con otros datos, las dos cosas en esa carpeta

limites.html se abre en cualquier navegador sin internet: al pasar por cada casilla salen todos los números.
La imagen necesita Chrome, Edge, Brave o el Chromium de Playwright. Sin ninguno, sale solo el HTML.
"""
import base64, glob, json, os, re, shutil, subprocess, sys, tempfile

AQUI = os.path.dirname(os.path.abspath(__file__))
datos = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else os.path.join(AQUI, 'datos.json')
otra = os.path.abspath(sys.argv[2]) if len(sys.argv) > 2 else None
if otra: os.makedirs(otra, exist_ok=True)
imagen = os.path.join(otra or os.path.normpath(os.path.join(AQUI, '..', '..', 'docs', 'img')), 'limites.png')

with open(datos, encoding='utf8') as f: d = json.load(f)
for a in d['aparatos']:
    for fila in a.get('filas', []):
        for c in fila.get('v', []): c['tps'] = min(20, round(1000 / c['ms'], 1))
with open(os.path.join(AQUI, 'plantilla.html'), encoding='utf8') as f: html = f.read()
with open(os.path.join(AQUI, 'letra-jersey-20.woff2'), 'rb') as f: letra = base64.b64encode(f.read()).decode()
html = html.replace('@@LETRA@@', letra).replace('@@DATOS@@', json.dumps(d, ensure_ascii=False).replace('</', '<\\/'))
pagina = os.path.join(otra or AQUI, 'limites.html')
with open(pagina, 'w', encoding='utf8') as f: f.write(html)

def navegador():
    v = os.path.expandvars
    rutas = sorted(glob.glob(v(r'%LOCALAPPDATA%\ms-playwright\chromium-*\chrome-win64\chrome.exe')), reverse=True)
    for base in (v('%ProgramFiles%'), v('%ProgramFiles(x86)%'), v('%LOCALAPPDATA%')):
        rutas += [os.path.join(base, p) for p in (r'Google\Chrome\Application\chrome.exe', r'Microsoft\Edge\Application\msedge.exe', r'BraveSoftware\Brave-Browser\Application\brave.exe')]
    rutas += ['/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'] + [shutil.which(n) or '' for n in ('google-chrome', 'chromium', 'chromium-browser', 'microsoft-edge', 'brave-browser')]
    return next((r for r in rutas if r and os.path.exists(r)), None)


nav = navegador()
if nav:
    url = 'file:///' + pagina.replace('\\', '/').lstrip('/') + '#imagen'
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as t:
        base = [nav, '--headless=new', '--disable-gpu', '--hide-scrollbars', '--user-data-dir=' + t]
        dom = subprocess.run(base + ['--window-size=1240,900', '--virtual-time-budget=2000', '--dump-dom', url], capture_output=True, timeout=90).stdout.decode('utf8', 'replace')
        m = re.search(r'data-alto="(\d+)"', dom)
        subprocess.run(base + ['--force-device-scale-factor=2', '--window-size=1240,' + (m[1] if m else '1500'), '--screenshot=' + imagen, url], capture_output=True, timeout=90)
print('Hecho:', pagina, 'y ' + imagen if nav else '(sin imagen: no encuentro Chrome, Edge ni Brave)')
