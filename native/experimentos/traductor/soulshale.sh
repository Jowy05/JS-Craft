#!/system/bin/sh
# soulshale.sh <segundos> [ram_MiB] [hilos] : Soulshale sin mods, con las mismas variables con que lo lanza la app
D=/data/local/tmp/jstrad; N=$D/soulshale; T=$1
for p in $(cat $D/pid 2>/dev/null); do kill -9 $p 2>/dev/null; done; sleep 0.3; mkdir -p $N/tmp; cd $N; rm -f out.log; chmod 755 soulshale
[ -f server.properties ] || printf 'online-mode=false\nwhite-list=false\nview-distance=8\nsimulation-distance=6\nserver-port=25565\n' > server.properties
export SOULSHALE_EULA=true SOULSHALE_COLOR=never SOULSHALE_PERFORMANCE__BUDGET__MEMORY=${2:-768} SOULSHALE_PERFORMANCE__BUDGET__CPU=${3:-3}.0 SOULSHALE_UPDATES__CHECK=false SOULSHALE_UPDATES__AUTO_UPDATE=false HOME=$N TMPDIR=$N/tmp SOULSHALE_ADMIN__CONTROL_SOCKET=@jscraft-prueba
setsid nohup ./soulshale run --dir $N > out.log 2>&1 < /dev/null &
P=$!; echo $P > $D/pid; setsid sh -c "sleep $T; kill -9 $P" > /dev/null 2>&1 < /dev/null &
echo pid $P
