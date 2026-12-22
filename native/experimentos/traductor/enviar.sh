#!/bin/bash
# enviar.sh <serie-adb> <nombre> : copia el servidor traducido al telefono (carpeta de pruebas de adb)
. "$(dirname "$0")/entorno.sh"; export MSYS_NO_PATHCONV=1; A="$ADB -s $1"; N=$2; W=$(cygpath -m "$TRABAJO/$N"); D=$EN_MOVIL/$N; Q=$(cygpath -m "$AQUI")
$A shell "mkdir -p $D/dex; rm -rf $D/dex/* $D/res $D/mods $D/.fabric $D/prebake"; $A push "$W/todo.zip" $D/dex/todo.zip | tail -1; $A push "$W/res.zip" "$W/disp.zip" $D/ | tail -1
$A push "$Q/servidor.sh" "$Q/precompilar.sh" $EN_MOVIL/ | tail -1; $A shell "cd $D && mkdir res && unzip -q res.zip -d res && unzip -q -o disp.zip && rm res.zip disp.zip; echo eula=${EULA:-false} > eula.txt; [ -f server.properties ] || printf 'online-mode=false\nwhite-list=false\nview-distance=8\nsimulation-distance=6\nsync-chunk-writes=false\nuse-native-transport=false\n' > server.properties; ls"
