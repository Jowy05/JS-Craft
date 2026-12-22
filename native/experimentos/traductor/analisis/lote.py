# lote.py carpeta desde hasta : lote con los mods de servidor (por descargas) de ese tramo + sus dependencias
import pickle,sys,os,shutil,json,zipfile
d,a,b=sys.argv[1],int(sys.argv[2]),int(sys.argv[3]); fuera=set(open('out/fuera.txt').read().split()) if os.path.exists('out/fuera.txt') else set()
rs=[r for r in pickle.load(open('out/fabric.pkl','rb')) if 'err' not in r]; byid={}
for r in rs:
    f=r['meta']['file']
    for i,x in enumerate(r['ids']):
        if x and (i==0 or x not in byid): byid[x]=f
    try:
        j=json.loads(zipfile.ZipFile('mods/fabric/'+f).read('fabric.mod.json').decode('utf-8-sig'),strict=False)
        for p in j.get('provides',[]) or []: byid.setdefault(p,f)
    except Exception: pass
deps={r['meta']['file']:r['deps'] for r in rs}; sl={r['meta']['file']:r['meta']['slug'] for r in rs}
srv=[r for r in rs if r['reach']>0 and r['env']!=['client'] and r['meta']['server']!='unsupported' and r['meta']['slug'] not in fuera and r['meta']['slug']!='fabric-api']
sel=[r['meta']['file'] for r in srv[a:b]]; todo=set(); falta={}
def mete(f,q):
    if f in todo: return True
    ok=[f]; pila=[f]; v={f}
    while pila:
        for x in deps.get(pila.pop(),[]):
            if x in('minecraft','java','fabricloader','fabric-loader','mixinextras') or x.startswith('fabric-') and x!='fabric-language-kotlin' or x=='fabric': continue
            g=byid.get(x)
            if not g or sl.get(g) in fuera: falta.setdefault(q,[]).append(x); return False
            if g not in v: v.add(g); ok.append(g); pila.append(g)
    todo.update(ok); return True
for f in sel: mete(f,sl[f])
todo.add('fabric-api.jar'); m=d+'/mods'; shutil.rmtree(m,ignore_errors=True); os.makedirs(m)
for f in todo: shutil.copy('mods/fabric/'+f,m)
con=[r for r in rs if r['meta']['file'] in todo]; mx=sum(1 for r in con if any(k not in('Accessor','Invoker') for k in r['kinds']))
print(d,'pedidos',len(sel),'en el lote',len(todo),'con parches',mx,'sin dependencia',falta)
