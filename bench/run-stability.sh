#!/bin/bash
# usage: run-stability.sh <base|mt> <label> [jvm options]   correctness and memory over many ticks; output in bench/results/stability-<label>.*
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; label=$2; shift 2
. "$ROOT/bench/jar.sh"
dir=$ROOT/bench/stab-$src; cd "$dir"
rm -rf world stab_? mut_a mut_b cycle result.txt   # only ever created by this check
port=25571; [ $src = mt ] && port=25572
"$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms2G -Xmx2G -Xlog:gc,safepoint:file="$ROOT/bench/results/stability-$label.gc.log" "$@" -jar "$JAR" --nogui --port $port > "$ROOT/bench/results/stability-$label.log" 2>&1 < /dev/null
cp result.txt "$ROOT/bench/results/stability-$label.txt"
