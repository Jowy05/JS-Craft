import json,sys,urllib.request,urllib.parse,time
UA={'User-Agent':'mods-survey/1.0'}
def get(path,**q):
    u='https://api.modrinth.com/v2/'+path
    if q: u+='?'+urllib.parse.urlencode(q)
    for i in range(6):
        try:
            return json.load(urllib.request.urlopen(urllib.request.Request(u,headers=UA),timeout=60))
        except urllib.error.HTTPError as e:
            if e.code==429: time.sleep(20); continue
            if e.code>=500: time.sleep(3); continue
            raise
        except Exception: time.sleep(2)
    raise RuntimeError(u)
