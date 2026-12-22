# Que necesita cada mod en el SERVIDOR: clases alcanzables desde sus puntos de entrada de servidor,
# API de Minecraft y del cargador que toca, y Mixins (parches al interior de Minecraft).
import sys,os,json,io,zipfile,re,collections,multiprocessing as mp,pickle
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from clase import parse
CLI=('net/minecraft/client/','com/mojang/blaze3d/','net/fabricmc/fabric/api/client/','net/neoforged/neoforge/client/','net/minecraftforge/client/','com/mojang/realmsclient/','org/lwjgl/','net/fabricmc/api/ClientModInitializer')
ENVC=('Lnet/fabricmc/api/Environment;','Lnet/neoforged/api/distmarker/OnlyIn;','Lnet/minecraftforge/api/distmarker/OnlyIn;')
INJ={'Inject','Redirect','ModifyArg','ModifyArgs','ModifyVariable','ModifyConstant','Overwrite','WrapOperation','WrapMethod','ModifyExpressionValue','ModifyReturnValue','WrapWithCondition','ModifyReceiver','Definition','Expression'}
def jl(b):
    t=b.decode('utf-8-sig','replace')
    try: return json.loads(t,strict=False)
    except Exception:
        t=re.sub(r'^\s*//.*$','',t,flags=re.M); t=re.sub(r'/\*.*?\*/','',t,flags=re.S); t=re.sub(r',(\s*[}\]])',r'\1',t)
        try: return json.loads(t,strict=False)
        except Exception: return None
def anval(anns,names):
    for t,d in anns:
        if t in names: return d
def side_client(c):
    d=anval(c.anns,ENVC)
    if d and d.get('value') in('CLIENT',): return True
    return any(x.startswith(CLI) for x in c.crefs)
def openjar(b,path,out,depth=0):
    z=zipfile.ZipFile(io.BytesIO(b)); names=z.namelist(); m=dict(path=path,depth=depth,classes={},mixcfg={},fmj=None,toml=None,services=[],data=0,assets=0,natives=0,aw=False)
    for n in names:
        if n.endswith('.class') and not n.startswith('META-INF/versions/') and 'module-info' not in n:
            try: c=parse(z.read(n))
            except Exception: c=None
            if c: m['classes'][c.name]=c
        elif n.startswith('data/') and not n.endswith('/'): m['data']+=1
        elif n.startswith('assets/') and not n.endswith('/'): m['assets']+=1
        elif n.endswith(('.so','.dll','.dylib','.jnilib')): m['natives']+=1
        elif n.startswith('META-INF/services/') and not n.endswith('/'):
            for l in z.read(n).decode('utf-8','replace').splitlines():
                l=l.split('#')[0].strip()
                if l: m['services'].append(l.replace('.','/'))
    if 'fabric.mod.json' in names: m['fmj']=jl(z.read('fabric.mod.json'))
    for t in('META-INF/neoforge.mods.toml','META-INF/mods.toml'):
        if t in names: m['toml']=z.read(t).decode('utf-8','replace'); break
    cfg=[]
    if m['fmj']:
        for x in m['fmj'].get('mixins',[]) or []:
            cfg.append((x,'*') if isinstance(x,str) else (x.get('config'),x.get('environment','*')))
        m['aw']=bool(m['fmj'].get('accessWidener'))
    elif m['toml']:
        cfg+=[(x,'*') for x in re.findall(r'config\s*=\s*"([^"]+\.json)"',m['toml'])]
        try: mf=z.read('META-INF/MANIFEST.MF').decode('utf-8','replace').replace('\r\n ','').replace('\n ','')
        except KeyError: mf=''
        for x in re.findall(r'MixinConfigs:\s*(.+)',mf): cfg+=[(y.strip(),'*') for y in x.split(',') if y.strip()]
        m['aw']=any('accesstransformer' in n for n in names)
    for f,env in dict.fromkeys(cfg):
        if f in names:
            j=jl(z.read(f))
            if j: m['mixcfg'][f]=(env,j)
    out.append(m)
    for n in names:
        if n.endswith('.jar') and (n.startswith('META-INF/jars/') or n.startswith('META-INF/jarjar/')):
            try: openjar(z.read(n),path+'!'+n,out,depth+1)
            except Exception: pass
def ismodule(m):
    i=(m['fmj'] or {}).get('id','') if isinstance(m['fmj'],dict) else ''
    return i=='fabric-api' or i=='fabric-api-base' or bool(re.match(r'fabric-[a-z0-9-]+-v\d+$',i)) or i.startswith('fabric-') and 'fabric-language' not in i and m['depth']>0
def work(a):
    d,meta=a; out=[]
    try: openjar(open(os.path.join(d,meta['file']),'rb').read(),meta['file'],out)
    except Exception as e: return dict(meta=meta,err=repr(e))
    loader='fabric' if out[0]['fmj'] and not d.rstrip('/').endswith('forge') else 'forge'
    allc={}; own=[m for m in out if not ismodule(m)]
    for m in own: 
        for k,c in m['classes'].items(): allc.setdefault(k,c)
    cli={k for k,c in allc.items() if side_client(c)}
    roots=set(); mixs={}; plugin=False; envs=set()
    for m in own:
        f=m['fmj'] if isinstance(m['fmj'],dict) else None
        if f and loader=='fabric':
            if m['depth']==0: envs.add(f.get('environment','*'))
            for k,v in (f.get('entrypoints') or {}).items():
                if k in('client','modmenu','emi','rei_client','jei_mod_plugin','preLaunch') or 'client' in k.lower(): 
                    if k!='preLaunch': continue
                for x in v if isinstance(v,list) else [v]:
                    x=x if isinstance(x,str) else x.get('value',''); roots.add(x.split('::')[0].replace('.','/'))
        elif loader=='forge':
            for k,c in m['classes'].items():
                for t,dd in c.anns:
                    if t.endswith('/fml/common/Mod;') or t.endswith('EventBusSubscriber;'):
                        v=dd.get('dist') or dd.get('value') if t.endswith('EventBusSubscriber;') else dd.get('dist')
                        if v in('CLIENT',['CLIENT']): continue
                        roots.add(k)
        for x in m['services']: roots.add(x)
        for f2,(env,j) in m['mixcfg'].items():
            pk=(j.get('package') or '').replace('.','/')
            if j.get('plugin'): plugin=True
            for sec in('mixins','server','client'):
                for x in j.get(sec) or []:
                    s='client' if sec=='client' or env=='client' else 'server'
                    mixs[pk+'/'+x.replace('.','/')]=s
    # alcanzables en servidor sin atravesar clases de cliente
    q=[r for r in roots if r in allc and r not in cli]; seen=set(q)
    q0=[k for k,s in mixs.items() if s=='server' and k in allc]
    srvmix=[]
    for k in q0:
        c=allc[k]; tg=c.mix or []
        if tg and all(t.startswith(CLI) for t in tg): continue
        srvmix.append(k)
        if k not in seen: seen.add(k); q.append(k)
    while q:
        c=allc[q.pop()]
        for x in c.crefs:
            if x in allc and x not in seen and x not in cli: seen.add(x); q.append(x)
    mc_c=set(); mc_m=set(); mc_f=set(); api_c=set(); api_m=set(); ext=set(); other=collections.Counter(); refl=0; asm=0; jdk=set(); threads=0
    API=('net/fabricmc/','net/neoforged/','net/minecraftforge/')
    for k in seen:
        c=allc[k]
        for x in c.crefs:
            if x.startswith('net/minecraft/') or x.startswith('com/mojang/'): mc_c.add(x)
            elif x.startswith(API) and x not in allc: api_c.add(x)
            elif x.startswith(('org/objectweb/asm','org/spongepowered/asm')) and k not in mixs: asm+=1
        for o,n,ds in c.mrefs:
            if o.startswith('net/minecraft/') or o.startswith('com/mojang/'): mc_m.add((o,n,ds))
            elif o.startswith(API) and o not in allc: api_m.add((o,n,ds))
            elif o.startswith('java/lang/reflect/') or (o=='java/lang/Class' and n in('forName','getDeclaredMethod','getDeclaredField','getMethod','getField')): refl+=1
            if o=='java/lang/Thread' and n=='start' or o.startswith('java/util/concurrent/Exec'): threads+=1
        for o,n,ds in c.frefs:
            if o.startswith('net/minecraft/') or o.startswith('com/mojang/'): mc_f.add((o,n,ds))
        for s in [c.sup]+c.ifs:
            if s and (s.startswith('net/minecraft/')) and k not in mixs: ext.add(s)
    injections=[]; acc=0; kinds=collections.Counter(); mixt=set()
    for k in srvmix:
        c=allc[k]; tg=[t for t in (c.mix or [])]
        inj=False
        for mm in c.methods:
            for t,dd in mm[3]:
                n=t.rstrip(';').split('/')[-1]
                if t.startswith(('Lorg/spongepowered/asm/mixin/','Lcom/llamalad7/mixinextras/')):
                    if n in INJ and n not in('Definition','Expression'):
                        inj=True; kinds[n]+=1
                        me=dd.get('method'); me=me if isinstance(me,list) else [me] if me else [mm[1]+mm[2]]
                        at=dd.get('at'); at=at if isinstance(at,list) else [at] if at else []
                        ats=[]
                        for a in at:
                            if isinstance(a,tuple): ats.append(str(a[1].get('value'))+(':'+str(a[1].get('target')) if a[1].get('target') else ''))
                        for x in tg:
                            for y in me: injections.append((x,str(y),n,'|'.join(ats)))
                    elif n in('Accessor','Invoker'): acc+=1; kinds[n]+=1
        # interfaz o campo anadido a una clase de Minecraft tambien cuenta como parche
        if not inj and (c.ifs and not (c.acc&0x200)): kinds['AddInterface']+=1; inj=True; injections+= [(x,'<interfaz>','AddInterface','') for x in tg]
        if inj: mixt|=set(tg)
    main=out[0]
    return dict(meta=meta,loader=loader,env=sorted(envs),nclasses=len(allc),ownclasses=len(main['classes']),reach=len(seen),reachsize=sum(allc[k].size for k in seen),clientclasses=len(cli),
        data=sum(m['data'] for m in own),assets=sum(m['assets'] for m in own),natives=sum(m['natives'] for m in own),aw=any(m['aw'] for m in own),
        srvmix=len(srvmix),climix=sum(1 for s in mixs.values() if s=='client'),kinds=dict(kinds),injections=injections,accessors=acc,mixtargets=sorted(mixt),mixplugin=plugin,
        mc_c=mc_c,mc_m=mc_m,mc_f=mc_f,api_c=api_c,api_m=api_m,ext=sorted(ext),refl=refl,asm=asm,threads=threads,
        nested=[m['path'].split('!')[-1].split('/')[-1] for m in out[1:]],kotlin=any(k.startswith('kotlin/') for k in allc) or any('kotlin' in str((m['fmj'] or {}).get('depends','')) for m in own if isinstance(m['fmj'],dict)),
        ids=[(m['fmj'] or {}).get('id') for m in out if isinstance(m['fmj'],dict)],deps=list(((main['fmj'] or {}).get('depends') or {}).keys()) if isinstance(main['fmj'],dict) else [])
if __name__=='__main__':
    d=sys.argv[1]; meta=json.load(open(os.path.join(d,'_meta.json'))); lim=int(sys.argv[3]) if len(sys.argv)>3 else 10**9
    with mp.Pool(16) as p: r=p.map(work,[(d,m) for m in meta[:lim]],chunksize=2)
    pickle.dump(r,open(sys.argv[2],'wb')); print(d,len(r),'errores',[ (x['meta']['slug'],x['err']) for x in r if 'err' in x][:8])
