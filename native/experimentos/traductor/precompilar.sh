#!/system/bin/sh
# precompilar.sh nombre [isa] [filtro] : codigo nativo por adelantado con el compilador del propio Android.
# Lo puede lanzar adb (Android 11+). Una app no puede (SELinux): ver "Precompilar" en LEEME.md
D=${D:-/data/local/tmp/jstrad}/$1/dex; ISA=${2:-$(getprop ro.product.cpu.abi | sed 's/arm64-v8a/arm64/')}; F=${3:-speed}; X=/apex/com.android.art/bin/dex2oat64; [ -e $X ] || X=/apex/com.android.runtime/bin/dex2oat
rm -rf $D/oat; mkdir -p $D/oat/$ISA; $X --dex-file=$D/todo.zip --oat-file=$D/oat/$ISA/todo.odex --class-loader-context=PCL[] --instruction-set=$ISA --compiler-filter=$F -j4; ls -la $D/oat/$ISA
