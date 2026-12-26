#!/bin/bash
# usage: run-kite-compare.sh <base|mt|folia> <none|typical|events|original-*> <label> [jvm options]
# CompareBench together with Kite on Paper, Foldpaper and Folia. "none": without Kite.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; kind=$2; label=$3; shift 3
. "$ROOT/bench/jar.sh"
cd "$ROOT/bench/kite-compare/$src"; rm -rf world result.txt plugins   # only ever created by this benchmark
mkdir -p plugins/bStats plugins/faststats; printf 'enabled: false\n' > plugins/bStats/config.yml; printf 'enabled=false\n' > plugins/faststats/config.properties
cp ../plugin/CompareBench.jar plugins/
if [ $kind != none ]; then mkdir -p plugins/Kite/scripts; cp ../../kite/download/Kite.jar plugins/; cp ../scripts/$kind/*.kts plugins/Kite/scripts/; fi
out="$ROOT/bench/results/kite-compare-$kind-$src-$label"
perl -e "alarm ${LIMIT:-400}; exec @ARGV" "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms3G -Xmx3G -Dfaststats.enabled=false -Dbench.gap=2048 "$@" -jar "$JAR" --nogui --port ${PORT:-25590} > "$out.log" 2>&1 < /dev/null || echo "exit $?"
{ [ -f result.txt ] && cat result.txt; grep -o 'KT .*' "$out.log" | tail -1; } > "$out.txt" || true
