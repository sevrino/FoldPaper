#!/bin/bash
# Kite on Paper, Foldpaper and Folia, two rounds, one server at a time (they would disturb each other); the second round in reverse order
cd "$(dirname "$0")"; export LIMIT=330
blocks=hoppers,redstone,pistons,water,crops
round() { n=$1; shift; for s in "$@"; do uptime | sed "s/.*load/$n $s load/"; ./run-kite-compare.sh $s events $n -Dbench.only=$blocks; ./run-kite-compare.sh $s typical $n; done; }
round 1 base mt folia; round 2 folia mt base
echo "all done $(date +%T)"
