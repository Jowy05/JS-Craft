# paquete.py <servidor> <salida> <carpeta en el movil> : lista de jars que se traducen y lo que hay que llevar al movil
import sys,os,re,zipfile,glob
s,w,dev=sys.argv[1:4]
est=lambda j:w+'/est/'+os.path.basename(j) if os.path.exists(w+'/est/'+os.path.basename(j)) else j  # con los edificios ya actualizados (Estructuras.java)
a=open(s+'/prebake/server.args',encoding='utf-8').read().replace('\\\\','/')
cp=re.search(r'^-cp\s+"([^"]+)"',a,re.M).group(1).split(';')
S=os.path.abspath(s).replace('\\','/')
jars=[j for j in cp if not re.search(r'/jna|oshi-core|-linux-|-osx-',j)]
open(w+'/jars.txt','w',newline='\n').write('\n'.join(jars))
z=zipfile.ZipFile(w+'/disp.zip','w',zipfile.ZIP_STORED); m={}
for j in cp:
    r=j[len(S)+1:] if j.startswith(S) else 'libraries/'+os.path.basename(j); m[j]=dev+'/'+r
    if not re.search(r'/jna|-linux-|-osx-',j): z.write(est(j),r)
orig=set()
for l in open(s+'/prebake/classpath-substitutes.properties',encoding='utf-8'):
    if l[0]!='#' and '=' in l:
        x,y=[re.sub(r'\\(.)',r'\1',q).replace('\\','/') for q in re.split(r'(?<!\\)=',l.strip(),maxsplit=1)]
        orig.add((x,y))
sub=''
for x,y in orig:
    r=x[len(S)+1:]; z.write(est(x),r); sub+='%s=%s\n'%(dev+'/'+r,m[y])
for d,_,f in os.walk(s+'/mods'):
    for q in f:
        r=os.path.relpath(os.path.join(d,q),s).replace('\\','/')
        if r not in z.namelist(): z.write(est(os.path.join(d,q)),r)
z.writestr('prebake/classpath-substitutes.properties',sub)
for q in('bake.properties','mixin-plugins.txt'): z.write(s+'/prebake/'+q,'prebake/'+q)
props={'prebake.classPath':':'.join(m[j] for j in cp if not re.search(r'/jna|-linux-|-osx-',j)),'java.class.path':':'.join(m[j] for j in cp if not re.search(r'/jna|-linux-|-osx-',j)),'prebake.bakeDir':dev+'/prebake','fabric.gameJarPath':dev+'/'+os.path.relpath(glob.glob(s+'/versions/*/server-*.jar')[0],s).replace('\\','/'),'jsc.main':'prebake.runtime.BakedServerMain','fabric.systemLibraries':m[cp[0]]+':'+m[cp[-1]],'java.home':'/system'}
z.writestr('cp-java.txt',':'.join(m[j] for j in cp if '/libraries/' in m[j] and 'prebake' not in j)); z.writestr('cp.txt',':'.join(m[j] for j in cp if '/mods/' in m[j] or 'processedMods' in m[j] or 'unsigned' in m[j] and '-server-' not in m[j])); z.writestr('jsc.properties','\n'.join('%s=%s'%k for k in props.items())); z.close(); print(len(jars),'jars',os.path.getsize(w+'/disp.zip')//2**20,'MB')
