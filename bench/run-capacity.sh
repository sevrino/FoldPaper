#!/bin/bash
# usage: run-capacity.sh <base|mt> <label> [jvm options]   runs the capacity benchmark in bench/capacity-<dir>
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; label=$2; shift 2
. "$ROOT/bench/jar.sh"
dir=$ROOT/bench/capacity-$src; cd "$dir"
rm -rf world bench_capacity result.txt   # only ever created by this benchmark
[ -f plugins/CapacityBench.jar ] || { echo "no CapacityBench.jar"; exit 1; }
perl -e 'alarm 270; exec @ARGV' "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms5G -Xmx5G "$@" -jar "$JAR" --nogui > "$ROOT/bench/results/capacity-$label.log" 2>&1 < /dev/null
cp result.txt "$ROOT/bench/results/capacity-$label.txt"
