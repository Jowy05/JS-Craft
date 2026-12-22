import pickle,sys,collections,json
rs=[r for r in pickle.load(open(sys.argv[1],'rb')) if 'err' not in r]
print('mods',len(rs)); 
def cat(r):
    env=r['env']; m=r['meta']
    code=r['ownclasses']>0 or r['nclasses']>0
    if env==['client'] or (m['server']=='unsupported'): return 'solo cliente'
    if not code: return 'solo datos (sin codigo)'
    if r['reach']==0: return 'sin codigo de servidor'
    if r['kinds'] and any(k not in('Accessor','Invoker') for k in r['kinds']): return 'servidor con Mixins que parchean'
    if r['accessors']: return 'servidor, solo Mixins de acceso'
    return 'servidor sin Mixins'
ct=collections.Counter(cat(r) for r in rs)
for k,v in ct.most_common(): print('  %-36s %4d  %4.1f%%'%(k,v,100*v/len(rs)))
sv=[r for r in rs if cat(r).startswith('servidor')]
print('con codigo de servidor:',len(sv))
print('  bibliotecas entre ellos:',sum('library' in r['meta']['cats'] for r in sv))
inj=[len(r['injections']) for r in sv]; inj.sort(); print('  inyecciones: mediana',inj[len(inj)//2],'max',inj[-1],'total',sum(inj))
print('  kinds',collections.Counter(k for r in sv for k,v in r['kinds'].items() for _ in range(v)).most_common())
pts=collections.Counter(); 
for r in sv:
    for p in {(a,b.split('(')[0]) for a,b,c,d in r['injections']}: pts[p]+=1
print('  metodos de Minecraft distintos parcheados:',len(pts),'clases:',len({a for a,b in pts}), 'usados por 1 solo mod:',sum(v==1 for v in pts.values()))
print('  top',[(a.split('/')[-1]+'.'+b,v) for (a,b),v in pts.most_common(25)])
allm=set(); allc=set(); allf=set(); api=set()
for r in sv: allm|=r['mc_m']; allc|=r['mc_c']; allf|=r['mc_f']; api|=r['api_c']
print('  union API Minecraft: clases',len(allc),'metodos(ref)',len(allm),'campos',len(allf),'| clases del cargador',len(api))
for f,n in(('reflexion',lambda r:r['refl']>0),('ASM propio',lambda r:r['asm']>0),('hilos propios',lambda r:r['threads']>0),('kotlin',lambda r:r['kotlin']),('nativos',lambda r:r['natives']>0),('hereda de clases de Minecraft',lambda r:bool(r['ext'])),('plugin de mixin',lambda r:r['mixplugin']),('access widener',lambda r:r['aw'])):
    print('   con',f,sum(map(n,sv)), '%.0f%%'%(100*sum(map(n,sv))/len(sv)))
