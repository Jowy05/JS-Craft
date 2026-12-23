#!/bin/bash
# Pasada completa con el motor real en dos emuladores a la vez (y con los papeles cambiados en la segunda).
# Uso: pasada.sh <serial1> <serial2> <nombre>     Antes: compilar e instalar (ver LEEME.md).
cd "$(dirname "$0")" || exit 1
mkdir -p salida
A="core spoof panic panic2 watchdog restart battery heat night review tuning datapacks back stall"
B="packs exports backups badconfig world busy queue crowd webserve delete joinorder hung external idlepregen"
tanda() { local ser=$1 pre=$2; shift 2; for sc in "$@"; do python -I drive.py "$ser" "$sc" 200 > "salida/$pre-$sc.txt" 2>&1; done; }
( tanda "$1" "$3" $A ) & ( tanda "$2" "$3" $B ) & wait
python show.py "$3"
