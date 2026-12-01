#!/usr/bin/env bash
# Hybrid search off and on: ben asks about an error code. Three documents have code tables in the
# same format (E- plus four digits), so only the exact code tells them apart. The app starts twice,
# with one document per answer (top-k 1), first with hybrid search off, then on.
# Needs the stack of run.sh (it leaves it running) and the built jar.
set -euo pipefail
cd "$(dirname "$0")"
PORT=${OPENARCH_PORT:-8080}
QUESTION=${1:-"What should I do about E-5521?"}

ask_with() { # hybrid on or off
  OPENARCH_URL=http://localhost:$PORT java -jar target/policy-assistant-*.jar \
    --spring.ai.vectorstore.openarch.hybrid-search="$1" \
    --spring.ai.vectorstore.openarch.retriever.top-k=1 > "app-hybrid-$1.log" 2>&1 &
  local pid=$!
  for _ in $(seq 120); do grep -q "Loaded .* chunks" "app-hybrid-$1.log" && break; sleep 1; done
  local json
  json=$(curl --get -s -f -u ben:ben --data-urlencode "q=$QUESTION" http://localhost:8090/ask)
  kill $pid; wait $pid 2>/dev/null || true
  python3 -I -c '
import json, sys
mode, raw = sys.argv[1:3]
a = json.loads(raw)
src = ", ".join("%s (%.2f)" % (s["file"], s["score"]) for s in a["sources"]) or "none"
print("hybrid %-3s source: %s" % (mode, src))
print("           answer: " + a["answer"].strip().replace("\n", " ")[:160])' "$1" "$json"
}

echo "ben asks: $QUESTION"
ask_with false
ask_with true
