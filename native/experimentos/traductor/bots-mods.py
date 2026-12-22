# bots-mods.py <host> <puerto> <n> <segundos> <saludo.json> [clave=valor...] : jugadores que entran en un servidor Fabric CON mods de contenido
# Un bot normal no puede: el servidor comprueba que lleva los mismos mods. Estos contestan lo mismo que un cliente real, que se captura una vez:
#   python espia.py 25600 127.0.0.1 25565 saludo.json      y entrar con un Minecraft que tenga el paquete puesto a 127.0.0.1:25600
# Los numeros de paquete salen del propio servidor: java -DbundlerMainClass=net.minecraft.data.Main -jar server.jar --reports  (generated/reports/packets.json)
# Andan por la superficie, suben escalones, rodean arboles, cavan, pegan a lo que tengan cerca y reaparecen. Resumen en JSON cada 2 s.
# Opciones: paquetes=<packets.json> proto=<version del protocolo> vd=<vision> radio=<bloques> cx= cz= modo=quieto nombre=<prefijo> cada=<segundos entre entradas>
#   ordenes=1 lee de la entrada "target N" (mas jugadores) y "quit"
import asyncio,json,sys,struct,zlib,time,random,math,threading,os
H,P,N,SEG=sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),float(sys.argv[4]); CAP=sys.argv[5]
OP=dict(x.split('=',1) for x in sys.argv[6:]); VD=int(OP.get('vd','8')); RADIO=float(OP.get('radio','40')); MODO=OP.get('modo','anda'); PRE=OP.get('nombre','Bot'); PROTO=int(OP.get('proto','776')); PASO=float(OP.get('paso','0.215'))
IDS=json.load(open(OP.get('paquetes','generated/reports/packets.json')))
def ids(f,l): return {k.replace('minecraft:',''):v['protocol_id'] for k,v in IDS[f][l].items()}
CS,CC,PS,PC=ids('configuration','serverbound'),ids('configuration','clientbound'),ids('play','serverbound'),ids('play','clientbound'); LC=ids('login','clientbound'); LS=ids('login','serverbound')
try: ET=json.load(open(OP.get('paquetes','generated/reports/packets.json').replace('packets.json','registries.json')))['minecraft:entity_type']['entries']
except OSError: ET={}
NOPEGAR={v['protocol_id'] for k,v in ET.items() if k.split(':')[1] in('item','experience_orb','arrow','spectral_arrow')}   # pegar a esto es motivo de expulsion
def vi(n):
    n&=0xffffffff; o=bytearray()
    while True:
        b=n&127; n>>=7
        if n: o.append(b|128)
        else: o.append(b); return bytes(o)
def rvi(b,i):
    r=s=0
    while True:
        x=b[i]; i+=1; r|=(x&127)<<s; s+=7
        if x<128: return (r-(1<<32) if r>=1<<31 else r),i
def cad(s): b=s.encode(); return vi(len(b))+b
# respuestas del cliente real, por canal
real=json.load(open(CAP)); RESP={}
for t,f,l,p,n,h in real:
    if f=='configuration' and l=='S' and p==CS['custom_payload']:
        b=bytes.fromhex(h); k,i=rvi(b,0); RESP.setdefault(b[i:i+k].decode(),[]).append(b[i+k:])
    if f=='configuration' and l=='S' and p==CS['select_known_packs']: PACKS=bytes.fromhex(h)
SIG={'minecraft:register':'minecraft:register','fabric:registry/sync':'fabric:registry/sync/complete','fabric:accepted_attachments_v1':'fabric:accepted_attachments_v1','c:version':'c:version','c:register':'c:register','fabric:custom_ingredient_sync':'fabric:custom_ingredient_sync',
 'frozenlib:registry_sync/handshake':'frozenlib:registry_sync/handshake_client','frozenlib:registry_sync/mod_protocol':'frozenlib:registry_sync/mod_protocol','frozenlib:registry_sync/end':'frozenlib:registry_sync/end_client'}
class Bot:
    def __init__(s,i):
        s.i=i; s.nom='%s%02d'%(PRE,i); s.fase='login'; s.comp=-1; s.x=s.y=s.z=None; s.alt={}; s.ents={}; s.rumbo=random.uniform(0,6.28); s.giro=0; s.sec=0; s.vida=20; s.est=dict(trozos=0,bytes=0,golpes=0,rotos=0,puestos=0,muertes=0,correcciones=0,pasos=0,tp=0); s.err=None; s.viva=False; s.t_in=None; s.eid=0; s.my=-64; s.ka=0; s.sueltos=0; s.vy=0
    async def conecta(s):
        s.t0=time.time(); s.r,s.w=await asyncio.open_connection(H,P,limit=2**24)
        s.manda_crudo(vi(0)+vi(PROTO)+cad(H)+struct.pack('>H',P)+vi(2)); s.manda_crudo(vi(LS['hello'])+cad(s.nom)+bytes(16))
    def manda_crudo(s,d):
        if s.comp>=0: d=(vi(len(d))+zlib.compress(d,1)) if len(d)>=s.comp else b'\0'+d
        s.w.write(vi(len(d))+d)
    def manda(s,pid,d=b''): s.manda_crudo(vi(pid)+d)
    async def lee(s):
        n=0; k=0
        while True:
            x=(await s.r.readexactly(1))[0]; n|=(x&127)<<k; k+=7
            if x<128: break
        d=await s.r.readexactly(n); s.est['bytes']+=n
        if s.comp>=0:
            k,i=rvi(d,0)
            if k: 
                if s.fase=='play':
                    z=zlib.decompressobj(); c=z.decompress(d[i:],8); pid,j=rvi(c,0)
                    if pid not in s.UTIL: return pid,None
                    return pid,(c+z.decompress(z.unconsumed_tail,3000 if pid==PC['level_chunk_with_light'] else 0) if pid!=PC['level_chunk_with_light'] else c+z.decompress(z.unconsumed_tail,3000))[j:]
                d=zlib.decompress(d[i:])
            else: d=d[i:]
        pid,j=rvi(d,0); return pid,d[j:]
    async def corre(s):
        try:
            await s.conecta(); tk=None
            while True:
                pid,d=await s.lee()
                if s.fase=='login':
                    if pid==LC['login_compression']: s.comp=rvi(d,0)[0]
                    elif pid==LC['custom_query']: m,_=rvi(d,0); s.manda(LS['custom_query_answer'],vi(m)+b'\0')
                    elif pid==LC['login_finished']: s.manda(LS['login_acknowledged']); s.fase='conf'; s.manda(CS['custom_payload'],cad('minecraft:brand')+cad('fabric')); s.manda(CS['client_information'],cad('es_es')+bytes([VD])+vi(0)+b'\x01\x7f'+vi(1)+b'\0\x01'+vi(2))
                    elif pid==LC['login_disconnect']: s.err='login: '+repr(d[:300]); return
                elif s.fase=='conf': 
                    if s.conf(pid,d): return
                elif d is not None and s.play(pid,d): return
                if s.viva and tk is None: tk=asyncio.create_task(s.anda())
                await s.w.drain()
        except (asyncio.IncompleteReadError,ConnectionError,OSError) as e: s.err=s.err or 'corte: %s'%type(e).__name__
        except asyncio.CancelledError: pass
        finally:
            s.viva=False
            try: s.w.close()
            except Exception: pass
    def conf(s,pid,d):
        if pid==CC['custom_payload']:
            k,i=rvi(d,0); c=d[i:i+k].decode()
            if c=='frozenlib:registry_sync/mod_protocol' or c in SIG:
                for r in RESP.get(SIG[c],[])[:1]: s.manda(CS['custom_payload'],cad(SIG[c])+r)
        elif pid==CC['ping']: s.manda(CS['pong'],d)
        elif pid==CC['keep_alive']: s.manda(CS['keep_alive'],d)
        elif pid==CC['select_known_packs']: s.manda(CS['select_known_packs'],PACKS)
        elif pid==CC['disconnect']: s.err='configuracion: '+repr(d[:400]); return True
        elif pid==CC['update_tags']:
            for r in RESP.get('fabric:recipe_sync/supported_serializers',[])[:1]: s.manda(CS['custom_payload'],cad('fabric:recipe_sync/supported_serializers')+r)
        elif pid==CC['code_of_conduct']: s.manda(CS['accept_code_of_conduct'])
        elif pid==CC['finish_configuration']: s.manda(CS['finish_configuration']); s.fase='play'
        return False
    def play(s,pid,d):
        if pid==PC['keep_alive']: s.manda(PS['keep_alive'],d); s.ka+=1
        elif pid==PC['ping']: s.manda(PS['pong'],d)
        elif pid==PC['login']: s.eid=struct.unpack('>i',d[:4])[0]; s.manda(PS['player_loaded'])
        elif pid==PC['chunk_batch_finished']: s.manda(PS['chunk_batch_received'],struct.pack('>f',25.0))
        elif pid==PC['player_position']:
            t,i=rvi(d,0); x,y,z=struct.unpack('>ddd',d[i:i+24]); yaw,pit=struct.unpack('>ff',d[i+48:i+56]); fl=struct.unpack('>i',d[i+56:i+60])[0]
            s.x=x+(s.x or 0 if fl&1 else 0); s.y=y+(s.y or 0 if fl&2 else 0); s.z=z+(s.z or 0 if fl&4 else 0); s.manda(PS['accept_teleportation'],vi(t)); s.manda(PS['move_player_pos_rot'],struct.pack('>dddff',s.x,s.y,s.z,0,0)+b'\0'); s.est['tp']+=1
            if not s.viva: s.viva=True; s.t_in=time.time(); s.cx,s.cz=(float(OP['cx']),float(OP['cz'])) if 'cx' in OP else (s.x,s.z)
            else: s.est['correcciones']+=1; s.giro=0
        elif pid==PC['level_chunk_with_light']:
            cx,cz=struct.unpack('>ii',d[:8]); n,i=rvi(d,8); s.est['trozos']+=1
            for _ in range(n):
                t,i=rvi(d,i); m,i=rvi(d,i)
                if t==4 and len(d)>=i+8*m: s.alt[(cx,cz)]=struct.unpack('>%dQ'%m,d[i:i+8*m])
                i+=8*m
        elif pid==PC['forget_level_chunk']: z,x=struct.unpack('>ii',d[:8]); s.alt.pop((x,z),None)
        elif pid==PC['add_entity']:
            e,i=rvi(d,0); i+=16; t,i=rvi(d,i); s.ents[e]=struct.unpack('>ddd',d[i:i+24])+(t,)
        elif pid==PC['remove_entities']:
            n,i=rvi(d,0)
            for _ in range(n): e,i=rvi(d,i); s.ents.pop(e,None)
        elif pid==PC['set_health']:
            s.vida=struct.unpack('>f',d[:4])[0]
            if s.vida<=0: s.est['muertes']+=1; s.manda(PS['client_command'],vi(0))
        elif pid==PC['respawn']: s.manda(PS['player_loaded']); s.ents.clear()
        elif pid==PC['disconnect']: s.err='expulsado: '+repr(d[:300]); return True
        elif pid==PC['start_configuration']: s.manda(PS['configuration_acknowledged']); s.fase='conf'
        return False
    def suelo(s,x,z):
        bx,bz=math.floor(x),math.floor(z); a=s.alt.get((bx>>4,bz>>4))
        if not a: return None
        k=((bz&15)<<4)|(bx&15); return s.my+((a[k//7]>>(9*(k%7)))&511)
    async def anda(s):
        if s.x is None: return
        sig=time.time(); n=0
        while s.viva:
            n+=1; s.manda(PS['client_tick_end'])
            if s.vida>0:
                if MODO=='quieto': 
                    if n%20==0: s.manda(PS['move_player_pos'],struct.pack('>ddd',s.x,s.y,s.z)+b'\x01')
                else: s.paso(n)
            sig+=.05; d=sig-time.time()
            if d<-2: sig=time.time()
            await asyncio.sleep(max(0,d))
    def paso(s,n):
        if s.giro<=0:
            dx,dz=s.cx-s.x,s.cz-s.z; s.rumbo=math.atan2(dz,dx)+random.uniform(-.6,.6) if dx*dx+dz*dz>RADIO*RADIO else random.uniform(0,6.283); s.giro=random.randint(40,200)
        s.giro-=1; nx,nz=s.x+math.cos(s.rumbo)*PASO,s.z+math.sin(s.rumbo)*PASO; g0=s.suelo(s.x,s.z); g=s.suelo(nx,nz)
        # el cuerpo mide 0,6: mirar tambien las esquinas
        gs=[s.suelo(nx+a,nz+b) for a in(-.3,.3) for b in(-.3,.3)]
        if g is None or None in gs: s.giro=0; s.manda(PS['move_player_status_only'],b'\x01'); return
        alto=max(gs)
        if alto-s.y>1.05 : s.giro=0; s.manda(PS['move_player_status_only'],b'\x01'); return   # pared o arbol: a otro lado
        yaw=math.degrees(s.rumbo)-90
        if alto>s.y+1e-6: s.y=float(alto); s.manda(PS['move_player_pos'],struct.pack('>ddd',s.x,s.y,s.z)+b'\0'); return   # sube el escalon y al siguiente ciclo avanza
        s.x,s.z=nx,nz; s.est['pasos']+=1
        if alto<s.y-1e-6: s.vy=min(s.vy+.08,1.5); s.y=max(float(alto),s.y-s.vy); en=s.y==alto
        else: s.vy=0; en=True
        s.manda(PS['move_player_pos_rot'],struct.pack('>dddff',s.x,s.y,s.z,yaw,10.0)+(b'\x01' if en else b'\0'))
        if n%10==0:
            c=[(e,p) for e,p in s.ents.items() if p[3] not in NOPEGAR and (p[0]-s.x)**2+(p[1]-s.y)**2+(p[2]-s.z)**2<9]
            if c: e,_=random.choice(c); s.manda(PS['attack'],vi(e)); s.manda(PS['swing'],vi(0)); s.est['golpes']+=1
        if n%60==(s.i*7)%60 and en:
            bx,by,bz=math.floor(s.x+math.cos(s.rumbo)*1.6),alto-1,math.floor(s.z+math.sin(s.rumbo)*1.6); h=s.suelo(bx+.5,bz+.5)
            if h is not None and abs(h-s.y)<=1:
                pos=((bx&0x3ffffff)<<38)|((bz&0x3ffffff)<<12)|((int(h)-1)&0xfff); s.sec+=1; s.manda(PS['player_action'],vi(0)+struct.pack('>Q',pos)+b'\x01'+vi(s.sec)); s.manda(PS['swing'],vi(0)); s.est['rotos']+=1
                if OP.get('romper')=='1': s.sec+=1; s.manda(PS['player_action'],vi(2)+struct.pack('>Q',pos)+b'\x01'+vi(s.sec))
Bot.UTIL=set(PC[k] for k in('keep_alive','ping','player_position','level_chunk_with_light','chunk_batch_finished','login','respawn','set_health','disconnect','add_entity','remove_entities','start_configuration','forget_level_chunk'))
bots=[]; meta=[N]; fin=[False]
def entrada():
    for l in sys.stdin:
        l=l.split()
        if not l: continue
        if l[0]=='target': meta[0]=int(l[1])
        elif l[0]=='quit': fin[0]=True
def resumen():
    v=[b for b in bots if b.viva]; tot={k:sum(b.est[k] for b in bots) for k in bots[0].est} if bots else {}
    return dict(t=round(time.time()-T0,1),dentro=len(v),pedidos=len(bots),errores=[(b.nom,b.err) for b in bots if b.err][:6],entrada_s=[round(b.t_in-b.t0,1) for b in bots if b.t_in],vida=[round(b.vida,1) for b in v],**tot)
async def main():
    global T0; T0=time.time(); ult=0; ts=[]
    if OP.get('ordenes')=='1': threading.Thread(target=entrada,daemon=True).start()
    while time.time()-T0<SEG and not fin[0]:
        vivos=[b for b in bots if not b.err]
        if len(vivos)<meta[0] and (not bots or bots[-1].viva or bots[-1].err or time.time()-bots[-1].t0>float(OP.get('cada','6'))) and len(bots)<meta[0]+int(OP.get('reintentos','4')): b=Bot(len(bots)); bots.append(b); b.t0=time.time(); ts.append(asyncio.create_task(b.corre()))
        if time.time()-ult>2: ult=time.time(); print(json.dumps(resumen()),flush=True)
        await asyncio.sleep(.2)
    print(json.dumps(resumen()),flush=True)
    for t in ts: t.cancel()
    await asyncio.gather(*ts,return_exceptions=True)
asyncio.run(main())
