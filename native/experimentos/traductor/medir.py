# medida.py serie puerto etiqueta bots seg_medida -- orden_de_arranque : arranca una variante, mete bots y mide RAM, CPU y tiempo por tick
import os,subprocess,sys,time,json,threading,re
ser,lp,et,n,secs=sys.argv[1],int(sys.argv[2]),sys.argv[3],int(sys.argv[4]),int(sys.argv[5]); orden=sys.argv[7]
adb=[os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe'),'-s',ser]
def sh(c,t=20): return subprocess.run(adb+['shell',c],capture_output=True,text=True,errors='replace',timeout=t,stdin=subprocess.DEVNULL).stdout
carp='hs' if '/hs.sh' in orden else orden.split('servidor.sh ')[1].split()[0]
sh('rm -rf /data/local/tmp/jstrad/%s/world'%carp); sh(orden); t0=time.time(); done=None
while time.time()-t0<90:
    o=sh('grep -c "Done (" /data/local/tmp/jstrad/%s/out.log'%carp).strip()
    if o.startswith('1'): done=time.time()-t0; break
    time.sleep(.5)
if not done: print(et,'NO ARRANCA',sh('tail -5 /data/local/tmp/jstrad/%s/out.log'%carp)); sys.exit(1)
def mem():
    s=sh('cat /proc/$(cat /data/local/tmp/jstrad/pid)/smaps_rollup'); g=lambda k:int((re.search(r'^%s:\s+(\d+)'%k,s,re.M) or [0,0])[1])//1024
    return g('Pss'),g('Pss_Anon') or g('Private_Dirty'),g('Pss_File')
def cpu():
    s=sh('cat /proc/$(cat /data/local/tmp/jstrad/pid)/stat').rsplit(')',1)[-1].split(); return (int(s[11])+int(s[12]))/100 if len(s)>12 else None
time.sleep(10); vac=mem(); c0=cpu(); time.sleep(10); cv=(cpu()-c0)/10*100
subprocess.run(adb+['forward','tcp:%d'%lp,'tcp:25565'],stdout=subprocess.DEVNULL)
b=subprocess.Popen([os.path.join(os.path.dirname(os.path.abspath(__file__)),'..','..','emulador','loadbot.exe'),'--host','127.0.0.1','--port',str(lp),'--movement','random','--radius','24','--log-chat','--view-distance','8'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf8',errors='replace')
last={}; chat=[]
def rd():
    for l in b.stdout:
        try: j=json.loads(l)
        except Exception: continue
        chat.append(str(j.get('json'))) if 'kind' in j else last.update(j)
threading.Thread(target=rd,daemon=True).start()
b.stdin.write('target %d\n'%n); b.stdin.flush(); time.sleep(30); c0=cpu(); t1=time.time(); ms=[]
while time.time()-t1<secs: time.sleep(5); ms.append(mem())
c1=cpu(); dt=time.time()-t1
b.stdin.write('say @bot00000 /tick query\n'); b.stdin.flush(); time.sleep(1.5)
q=re.search(r"rate.running', 'with': \['[\d.]+', '([\d.]+)'",' '.join(chat[-12:])); p=re.search(r"percentiles', 'with': \[([^\]]+)\]",' '.join(chat[-12:]))
mx=max(ms); md=sorted(ms)[len(ms)//2]
print('%-26s arranque %4.1fs | vacio Pss %d (propia %d, fichero %d) CPU %.0f%% | %d bots Pss %d (propia %d, fichero %d) max %d CPU %s%% | ms/tick %s [%s] | en linea %s'%(et,done,*vac,cv,n,*md,mx[0],round((c1-c0)/dt*100) if c0 and c1 else 'MUERTO',q[1] if q else '?',p[1] if p else '?',last.get('online')),flush=True)
b.stdin.write('quit\n'); b.stdin.flush()
try: b.wait(3)
except Exception: b.kill()
