# Baja los N mods mas descargados de Modrinth para una version y cargador, con sus metadatos.
import sys,os,json,time,urllib.request,concurrent.futures as cf,hashlib,threading
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from mr import get,UA
loader,gv,N,dest=sys.argv[1],sys.argv[2],int(sys.argv[3]),sys.argv[4]
os.makedirs(dest,exist_ok=True)
hits=[]; off=0
while len(hits)<N:
    r=get('search',facets=json.dumps([['project_type:mod'],['versions:'+gv],['categories:'+loader]]),index='downloads',limit=100,offset=off)
    if not r['hits']: break
    hits+=r['hits']; off+=100
hits=hits[:N]
lock=threading.Lock(); meta=[]; t0=[0.0]
def pace():
    with lock:
        d=t0[0]+0.21-time.time()
        if d>0: time.sleep(d)
        t0[0]=time.time()
def one(i,h):
    pace()
    vs=get('project/%s/version'%h['project_id'],loaders=json.dumps([loader]),game_versions=json.dumps([gv]),include_changelog='false')
    if not vs: return None
    v=vs[0]; f=next((x for x in v['files'] if x['primary']),v['files'][0])
    p=os.path.join(dest,h['slug']+'.jar')
    if not os.path.exists(p) or os.path.getsize(p)!=f['size']:
        for k in range(4):
            try:
                b=urllib.request.urlopen(urllib.request.Request(f['url'],headers=UA),timeout=180).read()
                if hashlib.sha1(b).hexdigest()!=f['hashes']['sha1']: raise IOError('sha1')
                open(p,'wb').write(b); break
            except Exception as e:
                time.sleep(2)
        else: return None
    return dict(rank=i+1,slug=h['slug'],title=h['title'],downloads=h['downloads'],client=h['client_side'],server=h['server_side'],cats=h['display_categories'],license=h.get('license'),version=v['version_number'],gvs=v['game_versions'],size=f['size'],deps=[(d.get('project_id'),d['dependency_type']) for d in v['dependencies']],file=os.path.basename(p))
with cf.ThreadPoolExecutor(10) as ex:
    for r in ex.map(lambda a:one(*a),enumerate(hits)):
        if r: meta.append(r)
json.dump(meta,open(os.path.join(dest,'_meta.json'),'w'),indent=0)
print(loader,gv,'pedidos',len(hits),'bajados',len(meta),'MB',sum(m['size'] for m in meta)//2**20)
