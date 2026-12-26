#!/bin/bash
# usage: run-kite.sh <base|mt> <blocks|typical|worlds> <label> [jvm options]   runs the Kite scripts of bench/kite/scripts/<kind>
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; kind=$2; label=$3; shift 3
. "$ROOT/bench/jar.sh"
cd "$ROOT/bench/kite/$src"; rm -rf world kt_1 kt_2 kt_3 kt_tmp bench_blocks result.txt plugins   # only ever created by this check
mkdir -p plugins/Kite/scripts plugins/bStats plugins/faststats; printf 'enabled: false\n' > plugins/bStats/config.yml; printf 'enabled=false\n' > plugins/faststats/config.properties
cp ../download/Kite.jar plugins/; cp ../scripts/$kind/*.kts plugins/Kite/scripts/
heap=3G; if [ $kind = worlds ]; then heap=2G; else cp ../../plugin-blocks/BlockBench.jar plugins/; fi
port=25585; [ $src = mt ] && port=25586
out="$ROOT/bench/results/kite-$kind-$label"
perl -e "alarm ${LIMIT:-200}; exec @ARGV" "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms$heap -Xmx$heap -Dfaststats.enabled=false -Dbench.events=true "$@" -jar "$JAR" --nogui --port $port > "$out.log" 2>&1 < /dev/null || echo "exit $?"
{ [ -f result.txt ] && cat result.txt; grep -o 'KT .*' "$out.log"; } > "$out.txt" || true
