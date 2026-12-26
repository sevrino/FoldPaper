#!/bin/bash
# usage: run-worlds.sh <base|mt> <label> [jvm options]   runs the benchmark with 4 worlds in bench/<dir>
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; label=$2; shift 2
. "$ROOT/bench/jar.sh"
cd "$ROOT/bench/$src"
rm -rf world result.txt   # only ever created by this benchmark
"$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xms3G -Xmx3G "$@" -jar "$JAR" --nogui > "$ROOT/bench/results/$label.log" 2>&1 < /dev/null
cp result.txt "$ROOT/bench/results/$label.txt"
