#!/system/bin/sh
# comparar-java.sh nombre segundos opciones... : el mismo servidor Fabric SIN traducir, con un Java 25 para Android en $D/jre
# (jre25-android de AngelAuraMC + libc++_shared.so del NDK en jre/lib; jlanza es ../lanzador-java.c compilado con el NDK)
D=${D:-/data/local/tmp/jstrad}; N=$1; T=$2; shift 2
for p in $(cat $D/pid 2>/dev/null); do kill -9 $p 2>/dev/null; done; sleep 0.3
mkdir -p $D/hs $D/tmp; cd $D/hs; for f in mods libraries versions; do [ -e $f ] || ln -s $D/$N/$f $f; done
cp $D/$N/eula.txt $D/$N/server.properties .; [ -f $D/$N/ops.json ] && cp $D/$N/ops.json .; rm -f out.log
export LD_LIBRARY_PATH=$D/jre/lib:$D/jre/lib/server TMPDIR=$D/tmp HOME=$D/hs
setsid nohup $D/jlanza $D/jre $* -Djava.home=$D/jre -Djava.io.tmpdir=$D/tmp -Djna.nosys=true -Dfabric.gameJarPath=$(ls $D/$N/versions/*/server-*.jar | head -1) -Djava.class.path=$(cat $D/$N/cp-java.txt) -- net/fabricmc/loader/impl/launch/knot/KnotServer nogui > out.log 2>&1 < /dev/null &
P=$!; echo $P > $D/pid; setsid sh -c "sleep $T; kill -9 $P" > /dev/null 2>&1 < /dev/null &
echo pid $P
