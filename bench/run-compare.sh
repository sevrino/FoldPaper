#!/bin/bash
# usage: run-compare.sh <base|mt|folia> <areas|capacity> <label> [jvm options]   the same benchmark plugin on Paper, Foldpaper and Folia
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; mode=$2; label=$3; shift 3
. "$ROOT/bench/jar.sh"
cd "$ROOT/bench/compare/$src"; rm -rf world result.txt   # only ever created by this benchmark
heap=3G; [ $mode = capacity ] && heap=6G
perl -e "alarm ${LIMIT:-400}; exec @ARGV" "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms$heap -Xmx$heap -Dbench.mode=$mode "$@" -jar "$JAR" --nogui > "$ROOT/bench/results/compare-$mode-$label.log" 2>&1 < /dev/null
cp result.txt "$ROOT/bench/results/compare-$mode-$label.txt"
