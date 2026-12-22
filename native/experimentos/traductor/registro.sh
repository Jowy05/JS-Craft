#!/system/bin/sh
# registro.sh <archivo_pid> <salida> <segundos> : memoria, CPU y temperatura cada pocos segundos, aunque se suelte el USB
P=$(cat $1); S=$3; exec > $2 2>/dev/null
while [ -d /proc/$P ]; do
  echo "@@ $(date +%s)"; cat /proc/$P/smaps_rollup; echo "stat $(cat /proc/$P/stat)"; echo "hilos $(ls /proc/$P/task | wc -l)"
  grep -E 'MemAvailable|SwapFree' /proc/meminfo; dumpsys battery | grep -E ' level| temperature| status| powered: true'
  for c in 0 4 7; do echo "freq$c $(cat /sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq)"; done
  for z in /sys/class/thermal/thermal_zone*; do echo "zona $(cat $z/type) $(cat $z/temp)"; done
  sleep $S
done
