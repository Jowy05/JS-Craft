# Rutas que usan los demas scripts. Se pueden cambiar desde fuera exportando la variable.
AQUI="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK=${ANDROID_SDK:-$(cygpath -m "$LOCALAPPDATA")/Android/Sdk}
D8=${D8:-$SDK/build-tools/36.1.0/lib/d8.jar}
ANDROID_JAR=${ANDROID_JAR:-$SDK/platforms/android-36.1/android.jar}
ADB=${ADB:-$SDK/platform-tools/adb.exe}
TRABAJO=${TRABAJO:-$AQUI/trabajo}                      # ignorado por git: aqui acaba codigo de Mojang, no se reparte
: "${JDK25:?exporta JDK25 con la carpeta de un JDK 25}"
EN_MOVIL=/data/local/tmp/jstrad
