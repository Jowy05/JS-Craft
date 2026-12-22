# junta.py carpeta : une mods.zip, juego.zip y libs.zip en todo.zip (classes.dex, classes2.dex...)
import zipfile,sys,re
d=sys.argv[1]; o=zipfile.ZipFile(d+'/todo.zip','w',zipfile.ZIP_STORED); n=0
for g in('mods','juego','libs'):
    z=zipfile.ZipFile(d+'/'+g+'.zip')
    for x in sorted((x for x in z.namelist() if x.endswith('.dex')),key=lambda x:int(re.sub(r'\D','',x) or 1)):
        n+=1; o.writestr('classes%s.dex'%('' if n==1 else n),z.read(x))
o.close(); print(n,'dex')
