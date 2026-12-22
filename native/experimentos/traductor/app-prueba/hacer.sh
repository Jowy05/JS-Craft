#!/bin/bash
set -e; cd "$(dirname "$0")"; SDK=${ANDROID_SDK:-$(cygpath -m "$LOCALAPPDATA")/Android/Sdk}; BT=$SDK/build-tools/36.1.0; JH=${JDK25:?exporta JDK25}; AJ=$SDK/platforms/android-36/android.jar
rm -rf out/*; NDK=$(ls -d "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin | tail -1); for a in x86_64 aarch64; do l=lib/$([ $a = aarch64 ] && echo arm64-v8a || echo $a); mkdir -p $l; "$NDK/clang" --target=$a-linux-android29 -shared -fPIC -O2 -o $l/libcd.so cd.c; done; mkdir -p out/c; "$JH/bin/javac" -nowarn --release 17 -cp $AJ -d out/c $(find src -name '*.java') 2>&1 | grep -v warning || true
(cd out/c && "$JH/bin/jar" cfM ../c.jar .); "$JH/bin/java" -cp $BT/lib/d8.jar com.android.tools.r8.D8 --release --min-api 29 --lib $AJ --output out out/c.jar
$BT/aapt2.exe link -o out/a.apk --manifest AndroidManifest.xml -I $AJ; (cd out && cp -r ../lib . && "$JH/bin/jar" uf0M a.apk classes.dex lib)
$BT/zipalign.exe -f 4 out/a.apk out/b.apk; [ -f clave.jks ] || "$JH/bin/keytool" -genkeypair -keystore clave.jks -storepass prueba -keypass prueba -alias p -keyalg RSA -dname CN=prueba -validity 1000 2>/dev/null
"$JH/bin/java" -jar $BT/lib/apksigner.jar sign --ks clave.jks --ks-pass pass:prueba --out out/prueba.apk out/b.apk; ls -la out/prueba.apk
