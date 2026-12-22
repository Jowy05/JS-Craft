#!/bin/bash
# traducir.sh <servidor-fabric> <nombre> [api]
#   servidor-fabric: carpeta creada con el instalador de Fabric (fabric-server-launch.jar) y con sus mods/
#   api: 36 (Android 16) o 29 (Android 10). Deja en $TRABAJO/<nombre>: todo.zip (codigo), res.zip y disp.zip
# Necesita: JDK25=<carpeta> y PREBAKE=<prebake.jar> (https://github.com/TheLinuxSeal/Prebake, Apache-2.0)
set -e; . "$(dirname "$0")/entorno.sh"; S=$(cd "$1" && pwd); N=$2; API=${3:-36}; W=$TRABAJO/$N; J="${JDK25:-}/bin"
: "${JDK25:?exporta JDK25 con la carpeta de un JDK 25}"; : "${PREBAKE:?exporta PREBAKE con la ruta de prebake.jar}"; export JAVA_HOME=$(cygpath -w "$JDK25")
mkdir -p "$W" "$TRABAJO/cache" "$TRABAJO/clases"; rm -rf "$W"/{shim,jsc,*.zip,*.jar}
echo "1/4 parches (Mixins) por adelantado"; "$J/java" -Xmx3g -jar "$PREBAKE" bake --server-dir "$(cygpath -m "$S")" > "$W/1-parches.log" 2>&1 || { tail -5 "$W/1-parches.log"; exit 1; }
JUEGO="$(cygpath -m "$(ls "$S"/versions/*/server-*.jar | head -1)")"; LIBS=$(find "$S/libraries" -name '*.jar' -exec cygpath -m {} \; | tr '\n' ';'); mkdir -p "$W/est-clases" "$W/est"
"$J/javac" -nowarn -cp "$JUEGO;$LIBS" -d "$(cygpath -m "$W/est-clases")" "$(cygpath -m "$AQUI/Estructuras.java")" && find "$S/mods" "$S/.fabric/processedMods" -name '*.jar' -exec cygpath -m {} \; > "$W/est-jars.txt"
"$J/java" -Xmx3g -cp "$(cygpath -m "$W/est-clases");$JUEGO;$LIBS" Estructuras "$(cygpath -m "$W/est")" "@$(cygpath -m "$W/est-jars.txt")" 2>&1 | tail -1
MSYS_NO_PATHCONV=1 python -I "$(cygpath -m "$AQUI")/paquete.py" "$(cygpath -m "$S")" "$(cygpath -m "$W")" "$EN_MOVIL/$N"
echo "2/4 reescribir a lo que hay en Android $API"
ASM=$(find "$S/libraries/org/ow2/asm" -name '*.jar' -exec cygpath -m {} \; | tr '\n' ';'); C=$(cygpath -m "$TRABAJO/clases"); M=$(cygpath -m "$W")
[ "$TRABAJO/clases/Trad.class" -nt "$AQUI/Trad.java" ] || "$J/javac" -nowarn -cp "$ASM" -d "$C" "$(cygpath -m "$AQUI/Trad.java")"
"$J/java" -Dapi=$API -cp "$C;$ASM" Trad "$M" "@$M/jars.txt" > "$W/2-reescribir.log"; tail -1 "$W/2-reescribir.log"
mkdir -p "$W/shim" "$W/jsc"; (cd "$W/jsc" && "$J/jar" xf ../libs.jar jsc)
F=$(find "$AQUI/src" "$AQUI/src-fabric" $([ $API -lt 33 ] && echo "$AQUI/src-android10") -name '*.java' -exec cygpath -m {} \;)
unzip -l "$W/mods.jar" | grep -q base/event/CombinedInvokerFactory.class || F=$(echo "$F" | grep -v 'FabEventos.java\|Bucle.java')
unzip -l "$W/mods.jar" | grep -q cca/internal/base/GenericContainerBuilder.class || F=$(echo "$F" | grep -v 'Cca.java')
"$J/javac" -nowarn -proc:none --release 25 -cp "$M/jsc;$M/libs.jar;$M/juego.jar;$M/mods.jar" -d "$M/shim" $F 2>&1 | grep -v "^Note" || true
[ -f "$W/shim/jsc/Main.class" ] || { echo "No compilan las piezas de src/jsc: mira el error de arriba"; exit 1; }
(cd "$W/shim" && "$J/jar" cfM ../shim.jar .); [ $API -lt 33 ] && "$J/java" -Dapi=$API -cp "$C;$ASM" Trad --uno "$M/shim.jar"
echo "3/4 convertir a DEX"
d8(){ H=$(cat "$W/$1.jar" ${2:-} | sha256sum | cut -c1-24)-$API; K="$TRABAJO/cache/$H.zip"; if [ ! -f "$K" ]; then "$J/java" -Xmx4g -cp "$D8" com.android.tools.r8.D8 --release --thread-count 8 --min-api $API --lib "$ANDROID_JAR" --output "$(cygpath -m "$K")" "$M/$1.jar" ${2:+"$(cygpath -m "$2")"} > "$W/3-$1.log" 2>&1 || { rm -f "$K"; echo "FALLA $1"; grep -m3 -A2 "^Error" "$W/3-$1.log"; return 1; }; fi; cp "$K" "$W/$1.zip"; }
d8 libs & a=$!; d8 juego & b=$!; d8 mods "$W/shim.jar" & c=$!; wait $a; wait $b; wait $c
echo "4/4 juntar en un solo paquete (por separado va 5 veces mas lento)"; python -I "$AQUI/junta.py" "$M"; ls -la "$W"/{todo,res,disp}.zip
