# Sourced by run-*.sh: sets JAR to the server to measure. "mt" is always the jar built last (./build.sh), others keep a
# server.jar in their folder. JAR=/path/to.jar before the command measures another one, such as an older build.
if [ -n "${JAR:-}" ]; then JAR=$(cd "$(dirname "$JAR")" && pwd)/$(basename "$JAR")
elif [ "$src" = mt ]; then JAR=$(ls -t "$ROOT"/Paper-mt/paper-server/build/libs/paper-paperclip-*.jar 2>/dev/null | head -1)
else JAR=server.jar; fi
[ "$JAR" = server.jar ] || [ -f "$JAR" ] || { echo "no server jar, run ./build.sh first" >&2; exit 1; }
[ "$JAR" = server.jar ] || echo "measuring $JAR of $(date -r "$JAR" '+%F %T')" >&2
