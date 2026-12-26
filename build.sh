#!/bin/bash
# Runs the tests first and only builds the server jar if all of them pass.
#   ./build.sh        tests of the threading features, then build
#   ./build.sh full   the whole server test suite, then build
#   ./build.sh dev <name>   tests of the threading features and a plain jar at the same time, kept for bench/quick.py as <name>.
#                     Takes seconds: skips the Paperclip jar and leaves the Gradle daemon running for the next time
set -euo pipefail
ROOT=$(cd "$(dirname "$0")" && pwd); cd "$ROOT/Paper-mt"
mkdir -p "$ROOT/.tools"
# the JDK in .tools if there is one, otherwise JAVA_HOME as it is
[ -d "$ROOT/.tools/jdk25/Contents/Home" ] && export JAVA_HOME=$ROOT/.tools/jdk25/Contents/Home
export GRADLE_USER_HOME=$ROOT/.tools/gradle-home
if [ "${1:-}" = dev ]; then
  ./gradlew :paper-server:jar :paper-server:test --tests '*worldthreading*' --console=plain > "$ROOT/.tools/dev.log" 2>&1 || { grep -E 'error:|FAILED' "$ROOT/.tools/dev.log" | head -30; exit 1; }
  python3 "$ROOT/bench/quick.py" save "${2:?name}"; echo "tests passed, saved as $2"; exit 0
fi
filter=(--tests '*worldthreading*'); [ "${1:-}" = full ] && filter=()
trap './gradlew --stop > /dev/null 2>&1 || true' EXIT
rm -rf paper-server/build/test-results/test   # so that only this run is reported
echo "1/2 tests"; status=0
./gradlew :paper-server:test ${filter[@]+"${filter[@]}"} --continue --console=plain > "$ROOT/.tools/test.log" 2>&1 || status=$?
python3 -I - paper-server/build/test-results/test <<'PY'
import glob,sys,xml.etree.ElementTree as E
t=[0]*4
for f in sorted(glob.glob(sys.argv[1]+'/*.xml')):
    r=E.parse(f).getroot(); n=[int(r.get(k)) for k in('tests','skipped','failures','errors')]; t=[a+b for a,b in zip(t,n)]
    if 'worldthreading' in f or n[2] or n[3]: print('  %-36s tests=%d skipped=%d failed=%d'%(r.get('name').split('.')[-1],n[0],n[1],n[2]+n[3]))
print('  total tests=%d skipped=%d failed=%d'%(t[0],t[1],t[2]+t[3])); sys.exit(0 if t[0] else 1)
PY
if [ $status != 0 ]; then echo "tests failed, not building"; grep -E 'error:|FAILED' "$ROOT/.tools/test.log" | head -30; exit 1; fi
echo "2/2 build"
./gradlew :paper-server:createPaperclipJar --console=plain > "$ROOT/.tools/build.log" 2>&1 || { tail -20 "$ROOT/.tools/build.log"; exit 1; }
ls -l paper-server/build/libs/paper-paperclip-*.jar
