# medir-mods.py <serie> <salida.json> <plan "2:60,4:60,8:60,10:75"> <saludo.json> [reales] [opciones de bots-mods.py...] : mide un servidor con mods ya encendido en el movil
# "reales" = cuantos Minecraft de verdad hay ya dentro; hasta el numero del plan, el resto son bots. Antes conviene calentarlo unos minutos con 10 jugadores.
# Pide el RCON encendido: enable-rcon=true, rcon.port=25575, rcon.password=prueba. En cada muestra pregunta al servidor cuantos jugadores hay y avisa si no cuadra.
import os,subprocess,sys,time,json,threading,re,socket,struct
ser,sal,plan,saludo=sys.argv[1:5]; reales=int(sys.argv[5]) if len(sys.argv)>5 else 0; extra=sys.argv[6:]; plan=[tuple(map(int,p.split(':'))) for p in plan.split(',')]
A=[os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe'),'-s',ser]; D='/data/local/tmp/jstrad'; T0=time.time(); lp=25600+(hash(ser)%50)
def sh(c,t=40): return subprocess.run(A+['shell',c],capture_output=True,timeout=t,stdin=subprocess.DEVNULL).stdout.decode('utf8','replace')
def di(*a): print('[%4.0f]'%(time.time()-T0),*a,flush=True)
subprocess.run(A+['forward','tcp:%d'%lp,'tcp:25565'],stdout=subprocess.DEVNULL); subprocess.run(A+['forward','tcp:%d'%(lp+100),'tcp:25575'],stdout=subprocess.DEVNULL)
class R:
    def __init__(s): s.s=None
    def m(s,t,b):
        d=struct.pack('<ii',1,t)+b.encode()+b'\0\0'; s.s.sendall(struct.pack('<i',len(d))+d)
        def lee(k):
            r=b''
            while len(r)<k:
                x=s.s.recv(k-len(r))
                if not x: raise OSError('cortado')
                r+=x
            return r
        n=struct.unpack('<i',lee(4))[0]; return lee(n)[8:-2].decode('utf8','replace')
    def c(s,o):
        for i in range(2):
            try:
                if not s.s: s.s=socket.create_connection(('127.0.0.1',lp+100),timeout=60); s.m(3,'prueba')
                return s.m(2,o)
            except OSError as e: s.s=None; err=str(e)
        return 'ERROR '+err
rc=R(); pid=sh('cat %s/pid'%D).strip()
def muestra():
    s=sh('P=%s; cat /proc/$P/smaps_rollup | grep -E "^(Pss|Pss_Anon|Private_Dirty|SwapPss):"; echo "stat $(cat /proc/$P/stat)"; grep MemAvailable /proc/meminfo; dumpsys battery | grep temperature; for z in /sys/class/thermal/thermal_zone*; do echo "z $(cat $z/type) $(cat $z/temp)"; done; cat /sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq'%pid)
    g=lambda k:int((re.search(r'^%s:\s+(\d+)'%k,s,re.M) or [0,0])[1])//1024; st=re.search(r'^stat (.+)$',s,re.M); c=st[1].rsplit(')',1)[-1].split() if st else []
    z=[int(v)/1000 if int(v)>1000 else int(v) for k,v in re.findall(r'^z (\S+) (-?\d+)$',s,re.M) if re.search('cpu|cluster',k,re.I) and int(v)>0]
    return dict(t=time.time(),ram=g('Pss'),propia=g('Pss_Anon') or g('Private_Dirty'),swap=g('SwapPss'),cpu=(int(c[11])+int(c[12]))/100 if len(c)>12 else None,libre=g('MemAvailable'),bat=int((re.search(r'temperature: (\d+)',s) or [0,0])[1])/10,chip=max(z) if z else 0)
def hay():
    m=re.search(r'There are (\d+) of',rc.c('list')); return int(m[1]) if m else -1
def tick():
    q=rc.c('tick query'); m=re.search(r'([\d.]+)\s*ms',q); p=re.findall(r'P(\d\d):\s*([\d.]+)',q); return (float(m[1]) if m else None,{k:float(v) for k,v in p},q if not m else '')
est={}; b=None
def lee(p):
    for l in p.stdout:
        try: est.update(json.loads(l))
        except Exception: est['raro']=l[:200]
fases=[]
for n,s in plan:
    nb=max(0,n-reales)
    if nb and not b:
        b=subprocess.Popen([sys.executable,'-I','-X','utf8',os.path.join(os.path.dirname(os.path.abspath(__file__)),'bots-mods.py'),'127.0.0.1',str(lp),str(nb),'99999',saludo,'ordenes=1']+extra,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf8',errors='replace'); threading.Thread(target=lee,args=(b,),daemon=True).start()
    elif b: b.stdin.write('target %d\n'%nb); b.stdin.flush()
    t1=time.time()
    while nb and est.get('dentro',0)<nb and time.time()-t1<120: time.sleep(1)
    di('fase %d jugadores (%d reales) | bots dentro %s en %.0f s | errores %s'%(n,min(n,reales),est.get('dentro',0),time.time()-t1,est.get('errores')))
    t1=time.time(); M=[]; K=[]
    while time.time()-t1<s:
        t2=time.time(); k=tick(); m=muestra(); m['hay']=hay(); M.append(m); K.append(k); di('   %s ms por ciclo %s | RAM %d MB (swap %d) libre %d | bat %.1f chip %.0f | EN EL SERVIDOR %d | bots %s %s'%(k[0],k[1],m['ram'],m['swap'],m['libre'],m['bat'],m['chip'],m['hay'],est.get('dentro',0),k[2][:80]))
        if m['cpu'] is None: di('EL SERVIDOR HA MUERTO'); break
        time.sleep(max(0,min(10,s/6)-(time.time()-t2)))
    fases.append(dict(n=n,dur=s,m=M,k=K,est=dict(est)))
    if M and M[-1]['cpu'] is None: break
if b:
    try: b.stdin.write('quit\n'); b.stdin.flush(); b.wait(6)
    except Exception: b.kill()
lista=rc.c('list'); json.dump(dict(fases=fases,lista=lista,plan=plan,extra=extra),open(sal,'w',encoding='utf8'))
print('\n%-10s %8s %6s %7s %7s %7s %6s %6s %6s %6s %6s'%('jugadores','ms/ciclo','TPS','P50','P95','P99','RAM','swap','libre','CPU%','bat')); med=lambda l: sorted(l)[len(l)//2] if l else 0
for f in fases:
    K=[k for k in f['k'] if k[0]]; M=[m for m in f['m'] if m['cpu'] is not None]
    if not K or len(M)<2: print(f['n'],'sin datos'); continue
    h=K[len(K)//3:]; ms=sum(k[0] for k in h)/len(h); g=lambda p:med([k[1].get(p,0) for k in h])
    js=[m['hay'] for m in M]; aviso='' if min(js)==max(js)==f['n'] else '  <<< NO VALE: habia de %d a %d jugadores, no %d'%(min(js),max(js),f['n'])
    print('%-10d %8.1f %6.1f %7.0f %7.0f %7.0f %6d %6d %6d %6.0f %6.1f'%(f['n'],ms,min(20,1000/ms),g('50'),g('95'),g('99'),max(m['ram'] for m in M),max(m['swap'] for m in M),min(m['libre'] for m in M),(M[-1]['cpu']-M[0]['cpu'])/(M[-1]['t']-M[0]['t'])*100,max(m['bat'] for m in M)),'| bots',{k:f['est'].get(k) for k in('dentro','correcciones','muertes','errores')},aviso)
print('al final:',lista[:200])
