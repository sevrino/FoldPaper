#!/bin/bash
# builds the plugin for run-compare.sh and copies it to the three servers
set -e
cd "$(dirname "$0")"; B=../.tools/jdk25/Contents/Home/bin; rm -rf plugin-compare/out; mkdir -p plugin-compare/out
$B/javac -nowarn -cp "$(find single-mt/libraries -name '*.jar' | tr '\n' ':')" -d plugin-compare/out plugin-compare/src/bench/*.java
cp plugin-compare/src/plugin.yml plugin-compare/out/; $B/jar cf plugin-compare/CompareBench.jar -C plugin-compare/out .
for s in base mt folia; do cp plugin-compare/CompareBench.jar compare/$s/plugins/; done
