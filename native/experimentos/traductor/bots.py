# bots.py serie puerto_local bots segundos [view] : mete bots en el servidor del emulador y resume lo que ven
import os,subprocess,sys,time,json,threading
ser,lp,n,secs=sys.argv[1],int(sys.argv[2]),int(sys.argv[3]),int(sys.argv[4]); vd=sys.argv[5] if len(sys.argv)>5 else '8'; mv=sys.argv[6] if len(sys.argv)>6 else 'random'
adb=[os.path.expandvars(r'%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe'),'-s',ser]
subprocess.run(adb+['forward','tcp:%d'%lp,'tcp:25565'],stdout=subprocess.DEVNULL)
b=subprocess.Popen([os.path.join(os.path.dirname(os.path.abspath(__file__)),'..','..','emulador','loadbot.exe'),'--host','127.0.0.1','--port',str(lp),'--movement',mv,'--radius','40','--log-chat','--view-distance',vd],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,encoding='utf8',errors='replace')
last={}; chat=[]; raro=[]
def rd():
    for l in b.stdout:
        try: j=json.loads(l)
        except Exception: raro.append(l.strip()); continue
        if 'kind' in j: chat.append(j)
        else: last.update(j)
threading.Thread(target=rd,daemon=True).start()
b.stdin.write('target %d\n'%n); b.stdin.flush(); t0=time.time()
say=sys.argv[7:] 
time.sleep(min(8,secs/2))
for s in say: b.stdin.write('say '+s+'\n'); b.stdin.flush(); time.sleep(1)
while time.time()-t0<secs: time.sleep(.2)
print({k:last.get(k) for k in('online','joined','bots','chunks','disconnected','failed','errors','kicked','entities') if k in last}); print('chat',[ (c.get('bot'),c['kind'],str(c.get('json'))[:260]) for c in chat][-30:]); print('otros',raro[:6])
b.stdin.write('quit\n'); b.stdin.flush()
try: b.wait(4)
except Exception: b.kill()
