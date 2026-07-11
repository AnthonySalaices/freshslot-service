#!/usr/bin/env bash
# The merge gate: build the service, (re)start it with the test-clock profile,
# and run the black-box suite from ../freshslot against it.
#
#   scripts/gate.sh                 # existing tiers (the frozen-v1 gate, 80 ITs)
#   scripts/gate.sh extended        # the 2.0 extended tier only
#   scripts/gate.sh all             # both
#
# Requires the toolchain in ~/tools (JDK 21 + Maven 3.9), per the suite README.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SUITE="$ROOT/../freshslot"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk-21.0.11+10}"
export PATH="$JAVA_HOME/bin:$HOME/tools/apache-maven-3.9.9/bin:$PATH"
TIER="${1:-existing}"

echo "== build =="
mvn -q -B -f "$ROOT/pom.xml" package -DskipTests

echo "== restart app =="
pkill -f 'freshslot-service-.*\.jar' 2>/dev/null && sleep 2 || true
nohup java -jar "$ROOT"/target/freshslot-service-*.jar \
  --spring.profiles.active=test-clock >"$ROOT/target/app.log" 2>&1 &
for i in $(seq 1 40); do
  curl -sf -m 1 localhost:8090/health >/dev/null && break
  sleep 1
  [ "$i" = 40 ] && { echo "app failed to start; tail of log:"; tail -20 "$ROOT/target/app.log"; exit 1; }
done
echo "app up on :8090"

run_suite() {
  echo "== suite: $1 =="
  mvn -B -f "$SUITE/pom.xml" -pl api-tests verify -Denv=local-app $2 \
    | grep -E 'Tests run: [0-9]+, Fail|BUILD' | tail -3
}

case "$TIER" in
  existing) run_suite "frozen v1 (all default tiers)" "" ;;
  extended) run_suite "extended (2.0)" "-Dgroups=extended" ;;
  all)      run_suite "frozen v1 (all default tiers)" ""
            run_suite "extended (2.0)" "-Dgroups=extended" ;;
  *) echo "unknown tier: $TIER" >&2; exit 2 ;;
esac
