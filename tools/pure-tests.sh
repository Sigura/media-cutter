#!/usr/bin/env bash
# The pure-Kotlin unit tests without Gradle or the Android SDK (as in Media Viewer): domain/*, file
# types and the animated-image containers, readers and writers. Needs a JDK 17+ (`java` on PATH, or
# JAVA_HOME). Downloads (kotlinc, JUnit, coroutines) go to $TYPECHECK_WORK, shared with tools/typecheck/run.sh.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/.." && pwd)"
W="${TYPECHECK_WORK:-${TMPDIR:-/tmp}/media-cutter-typecheck}"
mkdir -p "$W"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
command -v "$JAVA" >/dev/null || { echo "pure-tests: no java (set JAVA_HOME or put a JDK 17+ on PATH)" >&2; exit 1; }
KOTLINC="${KOTLINC:-$W/kotlinc}"
if [ ! -x "$KOTLINC/bin/kotlinc" ]; then
  echo "pure-tests: fetching kotlinc 2.1.20" >&2
  curl -sSfL --retry 4 --retry-delay 3 -o "$W/kotlinc.zip" https://github.com/JetBrains/kotlin/releases/download/v2.1.20/kotlin-compiler-2.1.20.zip
  unzip -q -o "$W/kotlinc.zip" -d "$W"
fi
# Maven Central, then its Apache mirror (repo1 sometimes answers 429 to busy build containers).
for j in junit/junit/4.13.2/junit-4.13.2 org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3 \
  org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.1/kotlinx-coroutines-core-jvm-1.10.1; do
  f="$W/$(basename $j).jar"
  [ -s "$f" ] && unzip -tq "$f" >/dev/null 2>&1 && continue
  [ -s "$W/jars/$(basename $j).jar" ] && cp "$W/jars/$(basename $j).jar" "$f" && continue
  curl -sSfL --retry 4 --retry-delay 3 -o "$f" "https://repo1.maven.org/maven2/$j.jar" ||
    curl -sSfL --retry 4 --retry-delay 3 -o "$f" "https://repo.maven.apache.org/maven2/$j.jar"
done
CO="$W/kotlinx-coroutines-core-jvm-1.10.1.jar"
M="$REPO/core/src/main/kotlin/com/mediacutter"
T="$REPO/core/src/test/kotlin/com/mediacutter"
OUT="$W/pure-out"
rm -rf "$OUT"
echo "pure-tests: compiling" >&2
"$KOTLINC/bin/kotlinc" -nowarn -cp "$W/junit-4.13.2.jar:$CO" -d "$OUT" \
  "$M"/domain/*.kt "$M"/domain/model/*.kt "$M"/data/anim/*.kt "$M/data/fs/FileTypes.kt" \
  "$T"/domain/*.kt "$T"/data/*.kt
CLASSES=$(cd "$OUT" && find . -name '*Test.class' ! -name '*$*' | sed 's|^\./||; s|\.class$||; s|/|.|g')
echo "pure-tests: running" >&2
"$JAVA" -cp "$OUT:$W/junit-4.13.2.jar:$W/hamcrest-core-1.3.jar:$CO:$KOTLINC/lib/kotlin-stdlib.jar" org.junit.runner.JUnitCore $CLASSES
