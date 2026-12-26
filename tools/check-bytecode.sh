#!/usr/bin/env bash
# Discord2FA v4, package P (spec A1.2): class-file version and Java 8 API check of the shaded jar.
#
#   tools/check-bytecode.sh [path/to/jar]
#
# 1. Reads the class-file major version (bytes 6-7) of EVERY .class in the jar and fails if any is > 52
#    (Java 8) outside META-INF/versions/.
# 2. Scans every class for references to JDK classes/members that Java SE 8 does not have, using the Java 8
#    signatures in the build JDK's lib/ct.sym (the data behind `javac --release 8`). Static evidence only.
#
# The same checks run in every `mvn -B -ntp clean package` (ShadedJarCheck, package phase); this script is for
# running them by hand on any jar. Exit code: 0 clean, 1 offenders, 2 usage/setup error.
set -euo pipefail
cd "$(dirname "$0")/.."

JAR="${1:-}"
if [[ -z "$JAR" ]]; then
  JAR="$(ls target/Discord2FA-*.jar 2>/dev/null | grep -v original | head -n 1 || true)"
fi
if [[ -z "$JAR" || ! -f "$JAR" ]]; then
  echo "No jar given and none in target/. Run: mvn -B -ntp clean package" >&2
  exit 2
fi
if [[ ! -f target/test-classes/io/github/eylexlive/discord2fa/buildcheck/BytecodeLevel.class ]]; then
  mvn -B -ntp -q test-compile
fi

status=0
java -cp target/test-classes io.github.eylexlive.discord2fa.buildcheck.BytecodeLevel "$JAR" 52 || status=1
echo
echo "Java 8 API scan (ct.sym release 8 of $(java -XshowSettings:properties -version 2>&1 | awk -F'= ' '/java.home/{print $2}')):"
if java -cp target/test-classes io.github.eylexlive.discord2fa.buildcheck.JdkApiScan "$JAR" > target/jdk8-api-scan.txt; then
  head -n 1 target/jdk8-api-scan.txt
else
  cat target/jdk8-api-scan.txt
  status=1
fi
exit $status
