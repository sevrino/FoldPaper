#!/bin/bash
# Paper, Foldpaper and Folia one after another, one round. "far": areas 2048 blocks apart, "near": 384.
cd "$(dirname "$0")"; export LIMIT=330
threads() { sed -i '' "s/^  threads: .*/  threads: $1/" compare/folia/config/paper-global.yml; }   # Folia starts with 1 on 8 cores
threads 4
for s in base mt folia; do ./run-compare.sh $s capacity far-$s -Dbench.gap=2048; ./run-compare.sh $s capacity near-$s -Dbench.gap=384; done
threads 1; ./run-compare.sh folia capacity far-folia-default -Dbench.gap=2048; threads 4
echo "all done $(date +%T)"
