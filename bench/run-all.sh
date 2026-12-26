#!/bin/bash
# Final comparison: original against the modified server as it starts by default (everything enabled).
# One server at a time, about 30 minutes. Results in bench/results: final-* (4 worlds), single-final-* (1 world),
# blocks-final-* (blocks in 1 world) and blocks-events-* (the same with plugins listening to every event).
cd "$(dirname "$0")"
# ./run-all.sh mt   measures only the modified server again, about 17 minutes
base() { [ "$ONLY" = mt ] || "$@"; }
ONLY=${1:-}
gc() { echo "-Xlog:gc,safepoint:file=$PWD/results/$1.gc.log"; }
E=-Dbench.events=true; OFF=-Dpaper.world-threading=false; T=-Dpaper.world-threading.trusted-plugins=WorldBench,SingleBench,BlockBench
for i in 1 2; do
  base ./run-blocks.sh base final-original-$i
  ./run-blocks.sh mt final-all-$i
  base ./run-single.sh base final-original-$i $(gc single-final-original-$i)
  ./run-single.sh mt final-all-$i $(gc single-final-all-$i)
  ./run-worlds.sh mt final-all-$i $(gc final-all-$i)
  base ./run-worlds.sh base final-original-$i $(gc final-original-$i)
  base ./run-blocks.sh base events-original-$i $E
  ./run-blocks.sh mt events-api-$i $E $T
  ./run-blocks.sh mt events-internal-$i $E
  ./run-worlds.sh mt final-api-$i $T
  ./run-single.sh mt final-api-$i $T
  if [ "$ONLY" != mt ]; then
    ./run-blocks.sh mt final-off-$i $OFF
    ./run-single.sh mt final-off-$i $OFF $(gc single-final-off-$i)
  fi
  echo "round $i done $(date +%T)"
done
