# medir-movil.py <serie> <nombre> <xmx> <salida.json> <plan> [opciones de la VM...]   plan: "0:40,1:90,3:180" = bots:segundos
# Mide en un telefono real: arranca el servidor traducido, mete bots desde el PC y resume RAM, CPU, bateria y ms por ciclo.
# El registro lo lleva el propio telefono (registro.sh), asi que aguanta que se suelte el cable.
# Con ORDEN="soulshale.sh 1500" y <nombre> = soulshale mide Soulshale sin mods (antes: copiar libsoulshale.so a jstrad/soulshale/soulshale).
import os,subprocess,sys,time,json,threading,re
ser,nom,xmx,sal,plan=sys.argv[1:6]; opts=' '.join(sys.argv[6:]); plan=[tuple(map(int,p.split(':'))) for p in plan.split(',')]
A=[os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe'),'-s',ser]; D='/data/local/tmp/jstrad'; T0=time.time()
def di(*a): print('[%5.0f]'%(time.time()-T0),*a,flush=True)
def adb(*a,t=60,crudo=False):
    for i in range(40):
        try: r=subprocess.run(A+list(a),capture_output=True,timeout=t,stdin=subprocess.DEVNULL)
        except subprocess.TimeoutExpired: di('adb tarda demasiado:',a[:2]); continue
        e=r.stderr.decode('utf8','replace')
        if r.returncode and re.search(r'not found|offline|no devices|unauthorized|closed',e):
            if i==0: di('USB SUELTO, espero:',e.strip()[:80])
            time.sleep(3); continue
        return r.stdout if crudo else r.stdout.decode('utf8','replace')
    raise SystemExit('el telefono no vuelve')
sh=lambda c,t=60: adb('shell',c,t=t)
aqui=os.path.dirname(os.path.abspath(__file__)); BOT=os.path.join(aqui,'..','..','emulador','loadbot.exe')
[adb('push',os.path.join(aqui,x),D+'/'+x) for x in ('registro.sh','soulshale.sh')]; total=sum(s for _,s in plan)+900
sh('rm -rf %s/%s/world %s/registro.txt'%(D,nom,D)); di('memoria antes:',sh('grep MemAvailable /proc/meminfo').strip()); di(sh('%s sh %s/%s'%(os.environ.get('PREVIO',''),D,os.environ.get('ORDEN') or 'servidor.sh %s %d %s %s'%(nom,total,xmx,opts))).strip()); t0=time.time()
sh('setsid nohup sh %s/registro.sh %s/pid %s/registro.txt 5 >/dev/null 2>&1 </dev/null &'%(D,D,D)); done=None; ult=''
while time.time()-t0<700:
    o=sh('P=$(cat %s/pid); [ -d /proc/$P ] && echo vivo || echo muerto; grep -a "Done (" %s/%s/out.log | head -1; tail -1 %s/%s/out.log'%(D,D,nom,D,nom)).strip().splitlines()
    if any('Done (' in l for l in o): done=time.time()-t0; di('ARRANCADO en %.0f s |'%done,[l for l in o if 'Done (' in l][0][-60:]); break
    if o and o[0]=='muerto': di('HA MUERTO',sh('tail -25 %s/%s/out.log'%(D,nom))); sys.exit(1)
    if o and o[-1]!=ult: ult=o[-1]; di('   ',ult[:150])
    time.sleep(2)
if not done: di('NO ARRANCA'); sys.exit(1)
est={'online':0}; chat=[]; b=None; fases=[]; ticks=[]
def lee(p):
    for l in p.stdout:
        try: j=json.loads(l)
        except Exception: continue
        if 'kind' in j: chat.append(str(j.get('json')))
        else: est.update(j)
def pregunta():
    chat.clear()
    try: b.stdin.write('say @bot00000 /tick query\n'); b.stdin.flush()
    except Exception: return None
    time.sleep(2.5); c=' '.join(chat); q=re.search(r"rate.running', 'with': \['([\d.]+)', '([\d.]+)'",c); p=re.search(r"percentiles', 'with': \[([^\]]+)\]",c)
    return (q[1],q[2],p[1] if p else '') if q else None
hora=lambda: int(sh('date +%s').strip() or 0)
for n,s in plan:
    if n and not b:
        adb('forward','tcp:25704','tcp:25565')
        b=subprocess.Popen([BOT,'--host','127.0.0.1','--port','25704','--movement','random','--radius','24','--log-chat','--view-distance','8'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf8',errors='replace'); threading.Thread(target=lee,args=(b,),daemon=True).start()
    if n: b.stdin.write('target %d\n'%n); b.stdin.flush()
    ini=hora(); t1=time.time(); di('fase: %d jugadores, %d s'%(n,s))
    while time.time()-t1<s:
        time.sleep(min(20,max(1,s-(time.time()-t1))))
        if n:
            q=pregunta(); ticks.append((hora(),n,q)); di('   en linea %s | ms por ciclo %s'%(est.get('online'),q))
    fases.append((n,ini,hora()))
if b:
    try: b.stdin.write('quit\n'); b.stdin.flush(); b.wait(4)
    except Exception: b.kill()
reg=adb('shell','cat %s/registro.txt'%D); log=sh('tail -c 6000 %s/%s/out.log'%(D,nom)); vivo=sh('[ -d /proc/$(cat %s/pid) ] && echo si || echo no'%D).strip()
json.dump(dict(arranque=done,fases=fases,ticks=ticks,registro=reg,log=log,vivo=vivo,plan=plan,xmx=xmx,opts=opts),open(sal,'w',encoding='utf8')); di('sigue vivo al acabar:',vivo); sh('kill -9 $(cat %s/pid)'%D)
M=[]
for t in reg.split('@@ ')[1:]:
    g=lambda k:int((re.search(r'^%s:\s+(\d+)'%k,t,re.M) or [0,0])[1])
    st=re.search(r'^stat (.+)$',t,re.M); c=st[1].rsplit(')',1)[-1].split() if st else None
    if not c or len(c)<13: continue
    z={a:int(v) for a,v in re.findall(r'^zona (\S+) (-?\d+)$',t,re.M)}
    M.append(dict(t=int(t.split()[0]),pss=g('Pss')//1024,propia=(g('Pss_Anon') or g('Private_Dirty'))//1024,swap=g('SwapPss')//1024,cpu=(int(c[11])+int(c[12]))/100,libre=g('MemAvailable')//1024,bat=int((re.search(r'temperature: (\d+)',t) or [0,0])[1])/10,nivel=int((re.search(r'level: (\d+)',t) or [0,0])[1]),z=z,f=[int(x)//1000 for x in re.findall(r'^freq\d (\d+)',t,re.M)]))
print('\n%-13s %6s %6s %6s %6s %6s %6s %7s %7s'%('fase','RAM','propia','swap','max','libre','CPU%','bat C','cpu C'))
def cpuT(m): v=[x/1000 if x>1000 else x for k,x in m['z'].items() if re.search('cpu|cluster|gold|silver',k,re.I) and x>0]; return max(v) if v else 0
for i,(n,a,z) in enumerate(fases):
    m=[x for x in M if a<=x['t']<=z]
    if len(m)<2: print(n,'sin datos'); continue
    med=lambda k: sorted(x[k] for x in m)[len(m)//2]
    print('%-13s %6d %6d %6d %6d %6d %6.0f %7.1f %7.0f'%('%d jug.'%n if n else 'vacio',med('pss'),med('propia'),med('swap'),max(x['pss'] for x in m),med('libre'),(m[-1]['cpu']-m[0]['cpu'])/(m[-1]['t']-m[0]['t'])*100,max(x['bat'] for x in m),max(map(cpuT,m))))
    q=[t[2] for t in ticks if t[1]==n and a<=t[0]<=z and t[2]]
    if q: print('              ms por ciclo:',' '.join(x[1] for x in q),'| ultimo, percentiles:',q[-1][2])
