#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

needs_java21() {
  local java_bin="${JAVA_HOME:-}/bin/java"
  [ -x "$java_bin" ] || return 0
  local major
  major="$("$java_bin" -version 2>&1 | sed -n '1s/.*version "\([0-9]*\).*/\1/p')"
  [ -n "$major" ] && [ "$major" -lt 21 ]
}
if needs_java21; then
  for candidate in /opt/homebrew/opt/openjdk@21 /opt/homebrew/opt/openjdk /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home; do
    if [ -x "$candidate/bin/java" ]; then
      export JAVA_HOME="$candidate"
      break
    fi
  done
fi
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "Java 21+ is required. Install OpenJDK 21 and set JAVA_HOME." >&2
  exit 1
fi
export PATH="$JAVA_HOME/bin:$PATH"

echo "==> Building shadcn/ui web console"
pnpm --dir "$ROOT/web" install --frozen-lockfile
pnpm --dir "$ROOT/web" build

echo "==> Packaging single JAR (web/dist -> static)"
python3 "$ROOT/deploy/notices.py"
mvn -f "$ROOT/server/pom.xml" clean verify

echo "==> Output: $ROOT/server/target/provid-mcp-0.1.0.jar"
