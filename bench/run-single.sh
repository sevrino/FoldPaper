#!/bin/bash
# usage: run-single.sh <base|mt> <label> [jvm options]   runs the single world benchmark in bench/single-<dir>
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; label=$2; shift 2
. "$ROOT/bench/jar.sh"
dir=$ROOT/bench/single-$src; cd "$dir"
rm -rf world bench_single result.txt   # only ever created by this benchmark
"$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms3G -Xmx3G "$@" -jar "$JAR" --nogui > "$ROOT/bench/results/single-$label.log" 2>&1 < /dev/null
cp result.txt "$ROOT/bench/results/single-$label.txt"
