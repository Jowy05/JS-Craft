"""Panel web con el servidor real encendido."""
import sys, json, socket, zipfile, io, time, http.client, threading, os
sys.stdout.reconfigure(encoding='utf8')
port, sid = int(sys.argv[1]), sys.argv[2]
T0 = time.time()
def check(n, ok, d=''): print(('PASS' if ok else 'FAIL') + f' | web: {n} | {str(d)[:260]} ({time.time() - T0:.1f} s)', flush=True)
tok = ''
def req(m, path, body=None, raw=None, t=70):
    c = http.client.HTTPConnection('127.0.0.1', port, timeout=t)
    h = {'X-Session-Token': tok} if tok else {}
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    c.request(m, path, data, h); r = c.getresponse(); b = r.read(); c.close(); return r.status, b
J = lambda b: json.loads(b)
# ataque sin PIN: JSON muy anidado
for n in (900, *[60000] * 5):  # repetido: si no se lee lo enviado, el motivo se pierde solo a veces
    try: st, _ = req('POST', '/api/login', raw=b'[' * n, t=8)
    except Exception as e: st = repr(e)
    check(f'login con {n} corchetes no tumba la app', st in (400, 403, 413), st)
st, b = req('GET', '/'); check('la app sigue viva', st == 200 and b'JS-Craft' in b, st)
st, b = req('POST', '/api/login', {'pin': '123456'}); tok = J(b).get('token', ''); check('entrar con PIN', st == 200 and tok, st)
st, b = req('GET', f'/api/overview?serverId={sid}'); o = J(b); check('resumen en línea con 1 jugador', o['detail']['status'] == 'ONLINE' and len(o['detail']['players']) == 1, o['detail']['status'])
st, b = req('GET', f'/api/radar?serverId={sid}'); check('radar', len(J(b)['players']) == 1)
st, b = req('POST', '/api/bossbar', {'serverId': sid, 'action': 'show', 'title': 'Web 24/7 «ñ»', 'color': 'red'}); check('barra superior', J(b)['ok'], b)
st, b = req('POST', '/api/server/command', {'serverId': sid, 'command': 'bossbar list'}); check('la barra existe en el motor', '24/7' in json.dumps(J(b)['feedback']), J(b))
st, b = req('POST', '/api/server/backup', {'serverId': sid}); check('crear copia', J(b)['ok'], b)
st, b = req('GET', f'/api/files/list?serverId={sid}'); fl = J(b); check('lista de copias sin «objects»', len(fl['backups']) == 1 and fl['backups'][0]['name'].endswith('.manifest'), fl['backups'])
def zf(b):
    try: return zipfile.ZipFile(io.BytesIO(b)).namelist()
    except Exception as e: return [f'!{e} {b[:120]!r}']
st, b = req('GET', f"/api/files/download?serverId={sid}&kind=backup&name={fl['backups'][0]['name']}"); n = zf(b); check('la copia descargada es un ZIP completo', st == 200 and any(x.endswith('level.dat') for x in n), (st, len(b), n[:4]))
st, w = req('GET', f'/api/files/download?serverId={sid}&kind=world'); n = zf(w); check('mundo en marcha: ZIP coherente', st == 200 and any(x.endswith('level.dat') for x in n), (st, len(w), n[:3]))
st, b = req('GET', f'/api/files/download?serverId={sid}&kind=bundle'); check('servidor completo en marcha: aviso claro', st == 409 and 'Det' in J(b)['error'], (st, b[:120]))
st, b = req('GET', f'/api/files/download?serverId={sid}&kind=log'); check('registro', st == 200 and b'Done' in b, st)
# subida rechazada: el motivo tiene que llegar aunque el fichero sea grande
try:
    big = os.urandom(30 * 1024 * 1024); st, b = req('POST', f'/api/files/upload-world?serverId={sid}', raw=big); check('subir mundo en marcha: llega el motivo', st == 409 and 'Det' in J(b)['error'], (st, b[:120]))
except Exception as e: check('subir mundo en marcha: llega el motivo', False, repr(e))
buf = io.BytesIO()
with zipfile.ZipFile(buf, 'w') as z: z.writestr('pack.mcmeta', json.dumps({'pack': {'description': 'x', 'min_format': 90, 'max_format': 200, 'pack_format': 101}})); z.writestr('data/js/function/hola.mcfunction', 'say hola')
st, b = req('POST', f'/api/files/upload-datapack?serverId={sid}&filename=prueba.zip', raw=buf.getvalue()); check('subir datapack', J(b).get('ok'), b)
time.sleep(2); st, b = req('POST', '/api/server/command', {'serverId': sid, 'command': 'datapack list'}); check('el motor ve el datapack', 'prueba' in json.dumps(J(b)), J(b)['feedback'])
buf2 = io.BytesIO(); zipfile.ZipFile(buf2, 'w').writestr('mod.jar', 'x')
st, b = req('POST', f'/api/files/upload-datapack?serverId={sid}&filename=mod.zip', raw=buf2.getvalue()); check('rechaza lo que no es datapack', st == 400, b)
for act, want in (('day', True), ('clear', True), ('op', True), ('deop', True), ('creative', True), ('heal_all', True), ('clean_mobs', True), ('clean_items', True)):
    st, b = req('POST', '/api/server/quick', {'serverId': sid, 'action': act, 'target': 'bot00000'}); check(f'acción {act}', J(b)['ok'] == want, J(b).get('message'))
st, b = req('POST', '/api/waypoints', {'serverId': sid, 'action': 'add', 'name': 'P', 'x': 10, 'y': 90, 'z': -5}); st, b = req('GET', f'/api/radar?serverId={sid}'); wp = J(b)['waypoints'][0]['id']
st, b = req('POST', '/api/waypoints', {'serverId': sid, 'action': 'tp', 'waypointId': wp, 'target': 'bot00000'}); check('TP a waypoint', J(b)['ok'], b)
st, b = req('POST', '/api/waypoints', {'serverId': sid, 'action': 'tp', 'waypointId': wp, 'target': 'Nadie'}); check('TP a ausente: error', not J(b)['ok'], b)
# 12 peticiones a la vez
res = []
ts = [threading.Thread(target=lambda: res.append(req('GET', f'/api/overview?serverId={sid}')[0])) for _ in range(12)]
[t.start() for t in ts]; [t.join() for t in ts]; check('12 resúmenes a la vez', res.count(200) == 12, res)
