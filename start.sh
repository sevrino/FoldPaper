#!/bin/bash
# Starts the modified server for long running use.
#   ./start.sh <server folder> [extra jvm options]
#   settings: HEAP=4G  GC=zgc|g1  REGIONS=true|false  COMPUTE=true|false
# The folder must hold your own server; accept the Minecraft EULA there yourself (eula.txt).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")" && pwd)
dir=${1:?usage: start.sh <server folder> [jvm options]}; shift
jar=$ROOT/Paper-mt/paper-server/build/libs/paper-paperclip-26.4.1.local-SNAPSHOT.jar
[ -f "$jar" ] || { echo "not built yet, run ./build.sh"; exit 1; }
cd "$dir"; mkdir -p logs
heap=${HEAP:-4G}
case ${GC:-zgc} in
  zgc) gc=-XX:+UseZGC ;;                       # collects while the server runs, uses more memory
  g1) gc=-XX:+UseG1GC ;;
  *) echo "GC must be zgc or g1"; exit 1 ;;
esac
options=(
  "$gc"
  -Xms"$heap" -Xmx"$heap"                      # a fixed size avoids pauses for resizing
  -XX:+AlwaysPreTouch                          # reserve the memory at the start, not in the middle of a tick
  -XX:+DisableExplicitGC                       # plugins must not trigger full collections
  -XX:+ExitOnOutOfMemoryError                  # stop instead of continuing with broken state, so it can be restarted
  -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=logs
  "-Xlog:gc*,safepoint:file=logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20M"
  -Dpaper.region-threading="${REGIONS:-true}"
  -Dpaper.compute-threading="${COMPUTE:-true}"
)
exec "$ROOT/.tools/jdk25/Contents/Home/bin/java" "${options[@]}" "$@" -jar "$jar" --nogui
