# purga.py carpeta puerto : arranca el lote en Java normal y va quitando los mods que ni ahi funcionan, hasta que arranca
import sys,os,re,json,zipfile,subprocess,time,glob,io,threading
d,port=sys.argv[1],sys.argv[2]; root=os.getcwd(); java=glob.glob(root+'/jdk/jdk-25*/bin/java.exe')[0]
s=open(d+'/server.properties').read(); s=re.sub(r'server-port=\d+','server-port='+port,s); open(d+'/server.properties','w').write(s)
def ids(f):
    r=set()
    def rec(b,n):
        z=zipfile.ZipFile(io.BytesIO(b))
        try: j=json.loads(z.read('fabric.mod.json').decode('utf-8-sig'),strict=False); r.add((j['id'],n)); [r.add((p,n)) for p in j.get('provides',[])]; dp.setdefault(f,set()).update((j.get('depends') or {}).keys()) if n==0 else None
        except Exception: pass
        for x in z.namelist():
            if x.startswith('META-INF/jars/') and x.endswith('.jar'): rec(z.read(x),n+1)
    rec(open(f,'rb').read(),0); return r
dp={}; M={f:ids(f) for f in glob.glob(d+'/mods/*.jar')}
def due(i):
    c=[(n,f) for f in M for (x,n) in M[f] if x==i]; return min(c)[1] if c else None
def quita(f,por):
    if not f or f not in M or f.endswith('fabric-api.jar'): return
    mine={x for x,_ in M.pop(f)}
    for k in range(40):
        try: os.remove(f); break
        except PermissionError: time.sleep(.5)
    left={x for q in M for x,_ in M[q]}; print('  fuera',os.path.basename(f),'|',por[:150],flush=True)
    for g in list(M):
        if g in M and any(x in mine and x not in left for x in dp.get(g,())): quita(g,'depende de '+os.path.basename(f))
t0=time.time()
for it in range(16):
    p=subprocess.Popen([java,'-Xmx2500m','-Duser.language=en','-Duser.country=US','-jar','fabric-server-launch.jar','nogui'],cwd=d,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf-8',errors='replace'); L=[]; ok=False; t=time.time(); w=threading.Timer(120,p.kill); w.start()
    for l in p.stdout:
        L.append(l)
        if 'Done (' in l: ok=True; p.stdin.write('stop\n'); p.stdin.flush()
    p.wait(); w.cancel(); time.sleep(1.5); T=''.join(L); open(d+'/purga.log','w',encoding='utf-8').write(T)
    if ok: print(d,'ARRANCA con',len(M),'mods tras',it,'vueltas',round(time.time()-t0),'s',flush=True); break
    bad=[]
    for m in re.finditer(r"provided by '([^']+)'",T): bad.append((m[1],m[0]))
    if 'Incompatible mods found' in T:
        seg=T[T.index('Incompatible mods found'):][:6000]
        for m in re.finditer(r"- (?:Mod )?'[^']*' \(([a-z0-9_\-]+)\)[^\n]*(?:requires|is incompatible|breaks|conflicts)[^\n]*",seg): bad.append((m[1],m[0]))
    for m in re.finditer(r"(?:Mixin apply for mod|from mod) ([a-z0-9_\-]+)(?: failed| ->)",T): bad.append((m[1],m[0]))
    if not bad:
        for m in re.finditer(r"Mixin apply for mod ([a-z0-9_\-]+) failed|([\w.\-]+\.json):[\w.$]+ from mod ([a-z0-9_\-]+)",T[-15000:]): bad.append((m[1] or m[3],m[0]))
    if not bad:
        i=T.find('Failed to start'); i=i if i>0 else T.find('Encountered an unexpected exception'); seg=T[i:i+9000]
        for m in re.finditer(r"at knot//([\w.$]+)\.",seg):
            c=m[1]
            if c.startswith(('net.minecraft','com.mojang','net.fabricmc')):
                h=re.search(re.escape(m[0])+r"[\w$]*\$([a-z0-9]{3}000)\$([a-z0-9_\-]+)\$",seg)
                if h: bad.append((h[2],'mixin '+h[0][:90]))
                continue
            k=c.replace('.','/')+'.class'
            for f in M:
                if k in zipfile.ZipFile(f).namelist(): bad.append((sorted(M[f],key=lambda a:a[1])[0][0],m[0])); break
            if bad: break
    n=len(M); hechos=set()
    for i,por in bad:
        f=due(i)
        if f and f not in hechos: hechos.add(f); quita(f,por.replace('\n',' '))
        if 'Incompatible' not in T and len(hechos)>=3: break
    if len(M)==n: print(d,'atascado:',T[-900:].replace('\n',' / ')[:900],flush=True); break
