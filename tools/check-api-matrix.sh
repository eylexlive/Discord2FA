#!/usr/bin/env bash
# Discord2FA v4, package P (spec A1.4): per-version API matrix.
#
#   tools/check-api-matrix.sh            OFFLINE apart from Maven dependency resolution: build
#                                        (mvn -B -ntp clean package), then copy the generated matrix to
#                                        docs/v4-notes/version-matrix.md. Uses the pins in pom.xml.
#   tools/check-api-matrix.sh --check-latest   NETWORK (curl of the Spigot repository's maven-metadata.xml): only
#                                        report whether the pom's pins are the newest 1.21.x / 26.x versions
#   tools/check-api-matrix.sh --latest   NETWORK: same lookup, then build the matrix against the newest versions
#
# The matrix itself is ApiMatrixCheck (package phase of every build): it resolves the real spigot-api jar (plus
# the bungeecord-chat, snakeyaml and guava versions that version's own pom declares) of 1.8.8, 1.12.2, 1.16.5,
# 1.20.4, latest 1.21.x and latest 26.x through Maven, extracts every server class/member/field/event the shaded
# jar references (constant pools and descriptors), the supertype linkage of every class extending or implementing
# server API, and every element compat.ReflectiveApi looks up, and fails on any absent-UNHANDLED cell.
# AuthMe / DiscordSRV references are extracted too once hook/* uses them.
# Every row is static only: no server is started.
set -euo pipefail
cd "$(dirname "$0")/.."

META_URL="https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/maven-metadata.xml"

# newest version whose base starts with $1 (e.g. "1.21." or "26."), numeric order, R0.2 after R0.1
latest() {
  curl -fsS "$META_URL" | tr -d ' \r' | grep -o '<version>[^<]*</version>' | sed 's/<[^>]*>//g' \
    | grep -E "^${1//./\\.}[0-9.]*-R[0-9.]+-SNAPSHOT$" \
    | awk -F'-' '{ split($1, b, "."); split(substr($2, 2), r, ".");
                   printf "%05d.%05d.%05d.%05d.%05d %s\n", b[1], b[2], (b[3]==""?0:b[3]), r[1], r[2], $0 }' \
    | sort | tail -n 1 | cut -d' ' -f2
}

pin() {
  sed -n "s:.*<$1>\(.*\)</$1>.*:\1:p" pom.xml | head -n 1
}

MODE="${1:-}"
case "$MODE" in
  ""|--check-latest|--latest) ;;
  *) echo "usage: $0 [--check-latest|--latest]" >&2; exit 2 ;;
esac

ARGS=()
if [[ -n "$MODE" ]]; then
  L121="$(latest 1.21.)"
  L26="$(latest 26.)"
  P121="$(pin matrix.5)"
  P26="$(pin matrix.6)"
  echo "Spigot snapshot repository: latest 1.21.x = $L121, latest 26.x = $L26"
  echo "pom pins:                    matrix.5 = $P121, matrix.6 = $P26"
  outdated=0
  [[ "$L121" == "$P121" ]] || { echo "  matrix.5 is not the latest 1.21.x"; outdated=1; }
  [[ "$L26" == "$P26" ]] || { echo "  matrix.6 is not the latest 26.x"; outdated=1; }
  if [[ "$MODE" == "--check-latest" ]]; then
    exit $outdated
  fi
  if [[ $outdated -eq 1 ]]; then
    ARGS+=("-Dmatrix.5=$L121" "-Dmatrix.6=$L26")
    echo "Building against the latest versions (pin drift of bungeecord-chat/snakeyaml/guava is reported by the build;"
    echo "update the matrix.N.* properties in pom.xml to what it says)."
  fi
else
  echo "Using the pom pins (matrix.5 = $(pin matrix.5), matrix.6 = $(pin matrix.6)); latest-ness not checked (offline mode)."
fi

mvn -B -ntp clean package "${ARGS[@]+"${ARGS[@]}"}"
cp target/build-checks/version-matrix.md docs/v4-notes/version-matrix.md
echo "Wrote docs/v4-notes/version-matrix.md"
