#!/system/bin/sh
# servidor.sh nombre segundos xmx [opciones...] : arranca el servidor traducido sobre el Java de Android (se cierra solo)
# VM=dalvikvm64 permite ajustar la memoria (-XX:HeapMinFree...); por defecto app_process, que es como corre una app
D=${D:-/data/local/tmp/jstrad}; N=$1; T=$2; X=$3; shift 3; VM=${VM:-app_process}
for p in $(cat $D/pid 2>/dev/null); do kill -9 $p 2>/dev/null; done; sleep 0.3; mkdir -p $D/tmp; cd $D/$N; rm -f out.log
export CLASSPATH=$D/$N/dex/todo.zip:$D/$N/res; [ -s cp.txt ] && CLASSPATH=$CLASSPATH:$(cat cp.txt); chmod 444 dex/todo.zip
P="-Xmx$X $* -Djsc.props=$D/$N/jsc.properties -Djava.io.tmpdir=$D/tmp"
if [ $VM = app_process ]; then setsid nohup app_process $P $D/$N jsc.Main nogui > out.log 2>&1 < /dev/null &
else setsid nohup $VM $P -Djsc.limite=true -cp "$CLASSPATH" jsc.Main nogui > out.log 2>&1 < /dev/null & fi
P=$!; echo $P > $D/pid; setsid sh -c "sleep $T; kill -9 $P" > /dev/null 2>&1 < /dev/null &
echo pid $P
