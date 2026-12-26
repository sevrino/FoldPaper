#!/bin/bash
# usage: run-skript-suite.sh <base|mt> <label> [jvm options]   runs Skript's own test scripts; results in bench/results/skript-suite-<label>.json
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); src=$1; label=$2; shift 2
. "$ROOT/bench/jar.sh"
cd "$ROOT/bench/skript/download/src/build/run/$src"; rm -rf world test_results.json plugins/Skript   # only ever created by this check
port=25581; [ $src = mt ] && port=25582
perl -e 'alarm 280; exec @ARGV' "$ROOT/.tools/jdk25/Contents/Home/bin/java" -Xmx3G -ea -Dskript.testing.enabled=true -Dskript.testing.dir="$ROOT/bench/skript/download/src/src/test/skript/tests" \
  -Dskript.testing.devMode=false -Dskript.testing.genDocs=false -Dskript.testing.junit=false -Dskript.testing.results=test_results.json -Ddisable.watchdog=true -Duser.language=en -Duser.country=US \
  "$@" -jar "$JAR" --nogui --port $port > "$ROOT/bench/results/skript-suite-$label.log" 2>&1 < /dev/null || echo "exit $?"
cp test_results.json "$ROOT/bench/results/skript-suite-$label.json"
