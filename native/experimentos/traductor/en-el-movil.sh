#!/system/bin/sh
# en-el-movil.sh [memoria] : TODA la traduccion dentro del telefono (hace falta el JRE de comparar-java.sh), con tiempos y pico de RAM.
# Antes hay que dejar en $D/tr: prebake.jar, d8.jar, trad.jar (clases de Trad), android.jar y m2/ (servidor Fabric con mods)
R=${D:-/data/local/tmp/jstrad}; T=$R/tr; M=${1:-900m}; cd $T/m2; export LD_LIBRARY_PATH=$R/jre/lib:$R/jre/lib/server TMPDIR=$T/w HOME=$T/w
mide(){ N=$1; shift; t0=$(cut -d" " -f1 /proc/uptime | tr -d .); "$@" > $T/w/$N.log 2>&1 & P=$!; H=0; while kill -0 $P 2>/dev/null; do h=$(grep VmHWM /proc/$P/status 2>/dev/null | tr -dc 0-9); [ -n "$h" ] && H=$h; sleep 0.2; done; wait $P; r=$?; t1=$(cut -d" " -f1 /proc/uptime | tr -d .); echo "$N: salida $r, $(( (t1-t0)/100 )) s, pico RAM $((H/1024)) MB"; }
J="$R/jlanza $R/jre -Xmx$M -XX:+UseSerialGC -Djava.home=$R/jre -Djava.io.tmpdir=$T/w"
CP=$(find $T/m2/libraries -name "*.jar" | tr "\n" ":"); rm -rf $T/w/bake $T/m2/.fabric; mkdir -p $T/w/bake $T/w/sal
mide 1-parches $J -javaagent:$T/prebake.jar=bake -Dfabric.gameJarPath=$T/m2/versions/26.4.1/server-26.4.1.jar -Dfabric.systemLibraries=$T/prebake.jar -Djava.class.path=$T/prebake.jar:$CP -- prebake/baker/BakerMain --out $T/w/bake --tool-jar $T/prebake.jar --side server -- nogui
ls -la $T/w/bake/overlay.jar
sed -n '/^-cp/,$p' $T/w/bake/server.args | tr -d '"' | tr ':' '\n' | grep '\.jar' | grep -v -E '/jna|oshi-core|-linux-|-osx-' > $T/w/jars.txt; wc -l $T/w/jars.txt
ASM=$(ls $T/m2/libraries/org/ow2/asm/*/*/*.jar | tr '\n' ':')
mide 2-reescribir $J -Djdk=1 -Djava.class.path=$T/trad.jar:$ASM -- Trad $T/w/sal @$T/w/jars.txt; tail -1 $T/w/2-reescribir.log
for g in ${GR:-mods juego libs}; do mide 3-convertir-$g $J -Djava.class.path=$T/d8.jar -- com/android/tools/r8/D8 --release --min-api 36 --thread-count 4 --lib $T/android.jar --output $T/w/sal/$g.zip $T/w/sal/$g.jar; ls -la $T/w/sal/$g.zip; done
