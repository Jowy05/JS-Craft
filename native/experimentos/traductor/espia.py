# espia.py <puerto de escucha> <host> <puerto> <saludo.json> : se pone en medio de un cliente y un servidor en modo offline y apunta lo que se dicen al entrar
# Se guarda al desconectar. Lo usa bots-mods.py para contestar como un cliente con el mismo paquete de mods.
import asyncio,sys,json,zlib,time
LP,H,P,SAL=int(sys.argv[1]),sys.argv[2],int(sys.argv[3]),sys.argv[4]
def vi(b,i):
    r=s=0
    while True:
        x=b[i]; i+=1; r|=(x&127)<<s; s+=7
        if x<128: return r,i
class Con:
    def __init__(s): s.fase='handshake'; s.comp=False; s.log=[]; s.t0=time.time(); s.play=0
    def apunta(s,lado,pk):
        pid,i=vi(pk,0); d=pk[i:]
        if s.fase=='play':
            s.play+=1
            if s.play<400 or (lado=='S' and s.play<4000): s.log.append((round(time.time()-s.t0,2),'play',lado,pid,len(d),d[:300].hex()))
        else: s.log.append((round(time.time()-s.t0,2),s.fase,lado,pid,len(d),d[:200000].hex() if lado=='S' else d[:400].hex()))
        if s.fase=='handshake': s.fase='login'
        elif s.fase=='login':
            if lado=='C' and pid==3: s.comp=True
            if lado=='S' and pid==3: s.fase='configuration'
        elif s.fase=='configuration' and lado=='S' and pid==3: s.fase='play'
async def pasa(c,lado,r,w):
    buf=b''
    try:
        while True:
            d=await r.read(65536)
            if not d: break
            w.write(d); await w.drain(); buf+=d
            while True:
                try: n,i=vi(buf,0)
                except IndexError: break
                if len(buf)<i+n: break
                pk=buf[i:i+n]; buf=buf[i+n:]
                if c.comp:
                    k,i=vi(pk,0); pk=zlib.decompress(pk[i:]) if k else pk[i:]
                c.apunta(lado,pk)
    except (ConnectionError,OSError): pass
    finally: w.close()
async def main():
    async def nuevo(r,w):
        c=Con(); r2,w2=await asyncio.open_connection(H,P)
        await asyncio.gather(pasa(c,'S',r,w2),pasa(c,'C',r2,w)); 
        if c.fase!='login': json.dump(c.log,open(SAL,'w')); print('guardado',len(c.log),flush=True)
    s=await asyncio.start_server(nuevo,'127.0.0.1',LP); print('escuchando',LP,flush=True)
    async with s: await s.serve_forever()
asyncio.run(main())
