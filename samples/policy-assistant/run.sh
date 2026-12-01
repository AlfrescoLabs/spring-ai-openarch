#!/usr/bin/env bash
# Starts Hyland OpenArch and the policy assistant, asks the same questions as ana (HR), ben (IT)
# and carla (staff), and checks that each one gets only the sources they may read.
# Needs Docker, Docker Model Runner with ai/mxbai-embed-large and the chat model, and Java 17+.
set -euo pipefail
cd "$(dirname "$0")"
PORT=${OPENARCH_PORT:-8080}
APP=http://localhost:8090

if ! ls target/policy-assistant-*.jar >/dev/null 2>&1; then
  mvn -B -q -DskipTests package
fi

OPENARCH_PORT=$PORT docker compose -f docker/compose.yaml up -d --wait openarch-app
OPENARCH_PORT=$PORT docker compose -f docker/compose.yaml run --rm policies-folder

OPENARCH_URL=http://localhost:$PORT java -jar target/policy-assistant-*.jar > app.log 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true' EXIT
for _ in $(seq 120); do
  grep -q "Loaded .* chunks" app.log && break
  kill -0 $APP_PID 2>/dev/null || { cat app.log; exit 1; }
  sleep 1
done
grep "Loaded .* chunks" app.log

ask() { # user, question, [department]
  local args=(--get -s -f -u "$1:$1" --data-urlencode "q=$2")
  [ $# -gt 2 ] && args+=(--data-urlencode "department=$3")
  curl "${args[@]}" "$APP/ask"
}

check() { # label, json, must, must-not (comma lists of source file names)
  python3 -I -c '
import json, sys
label, raw, must, never = sys.argv[1:5]
answer = json.loads(raw)
files = {s["file"] for s in answer["sources"]}
ok = all(f in files for f in must.split(",") if f) and not any(f in files for f in never.split(",") if f)
print(("PASS " if ok else "FAIL ") + label + ": "
      + ", ".join("%s (%.2f)" % (s["file"], s["score"]) for s in answer["sources"]))
print("     " + answer["answer"].strip().replace("\n", " ")[:200])
sys.exit(0 if ok else 1)' "$@"
}

SALARY="What is the yearly salary for job level 1?"
VPN="What does error VPN-417 mean?"
HR=salary-bands-2026.md,parental-leave-2026.md
IT=vpn-setup-2026.md,password-policy-2026.md
fail=0
check "ana asks about salaries"   "$(ask ana "$SALARY")"   salary-bands-2026.md "$IT" || fail=1
check "ben asks about salaries"   "$(ask ben "$SALARY")"   ""                   "$HR" || fail=1
check "carla asks about salaries" "$(ask carla "$SALARY")" ""                   "$HR,$IT" || fail=1
check "ben asks about VPN-417"    "$(ask ben "$VPN")"      vpn-setup-2026.md    "$HR" || fail=1
check "ana asks about VPN-417"    "$(ask ana "$VPN")"      ""                   "$IT" || fail=1
check "carla asks about holidays, company only" \
  "$(ask carla "How many days of holiday do I have?" company)" holiday-calendar-2026.md "$HR,$IT" || fail=1
[ "$(curl -s -o /dev/null -w '%{http_code}' -u ana:wrong "$APP/ask?q=hi")" = 401 ] \
  && echo "PASS a wrong password gets 401" || { echo "FAIL a wrong password"; fail=1; }

[ $fail = 0 ] && echo "ALL PASS" || echo "SOME CHECKS FAILED"
exit $fail
