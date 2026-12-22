import sys,glob,os
sys.stdout.reconfigure(encoding='utf8')
pre=sys.argv[1]; d=os.path.join(os.path.dirname(os.path.abspath(__file__)),'salida'); P=F=0
for f in sorted(glob.glob(f'{d}/{pre}-*.txt'), key=os.path.getmtime):
    t=open(f,encoding='cp1252',errors='replace').read()
    try: t=open(f,encoding='utf8').read()
    except Exception: pass
    L=t.splitlines(); p=sum(l.startswith('PASS') for l in L); q=sum(l.startswith('FAIL') for l in L); P+=p; F+=q
    end=any(l.startswith('END') for l in L)
    print(f'== {os.path.basename(f)} pass={p} fail={q}'+('' if end else '  *** SIN TERMINAR'))
    for l in L:
        if l.startswith('FAIL') or (not l.startswith(('PASS','BEGIN','END','arranque')) and '-v' in sys.argv): print('  ',l[:420])
print('TOTAL',P,'ok',F,'fallos')
