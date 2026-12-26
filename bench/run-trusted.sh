#!/bin/bash
# The benchmark plugins read statistics through reflection, so they are isolated like plugins using internals.
# This runs them as trusted, which is how plugins using only the API are treated.
cd "$(dirname "$0")"; T=-Dpaper.world-threading.trusted-plugins=WorldBench,SingleBench
for i in 1 2; do ./run-worlds.sh mt final-api-$i $T; ./run-single.sh mt final-api-$i $T; echo "round $i done"; done
