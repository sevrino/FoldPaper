#!/bin/bash
# usage: run-blocks.sh <base|mt> <label> [jvm options]   runs the block benchmark in bench/blocks-<dir>
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; label=$2; shift 2
. "$ROOT/bench/jar.sh"
dir=$ROOT/bench/blocks-$src; cd "$dir"
rm -rf world bench_blocks result.txt   # only ever created by this benchmark
[ -f plugins/BlockBench.jar ] || { echo "no BlockBench.jar"; exit 1; }
perl -e 'alarm 240; exec @ARGV' "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms3G -Xmx3G "$@" -jar "$JAR" --nogui > "$ROOT/bench/results/blocks-$label.log" 2>&1 < /dev/null
cp result.txt "$ROOT/bench/results/blocks-$label.txt"
