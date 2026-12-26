#!/bin/bash
# usage: run-skript.sh <base|mt> <blocks|typical|worlds> <label> [jvm options]   runs a script of bench/skript/scripts; "worlds" starts the server twice to check saved variables
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; kind=$2; label=$3; shift 3
. "$ROOT/bench/jar.sh"
cd "$ROOT/bench/skript/scen-$src"; rm -rf world sk_1 sk_2 sk_3 sk_tmp bench_blocks result.txt plugins   # only ever created by this check
mkdir -p plugins/Skript/scripts plugins/bStats; printf 'enabled: false\n' > plugins/bStats/config.yml
cp ../download/Skript-2.17.2.jar plugins/Skript.jar; cp ../config.sk plugins/Skript/; cp ../scripts/$kind.sk plugins/Skript/scripts/
[ $kind != worlds ] && cp ../../plugin-blocks/BlockBench.jar plugins/
port=25583; [ $src = mt ] && port=25584
out="$ROOT/bench/results/skript-$kind-$label"; : > "$out.log"; runs=1; [ $kind = worlds ] && runs=2
for ((i = 0; i < runs; i++)); do
  perl -e 'alarm 240; exec @ARGV' "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms3G -Xmx3G -Dbench.events=true "$@" -jar "$JAR" --nogui --port $port >> "$out.log" 2>&1 < /dev/null || echo "exit $?"
done
{ [ -f result.txt ] && cat result.txt; grep -o 'SK .*' "$out.log"; } > "$out.txt" || true
