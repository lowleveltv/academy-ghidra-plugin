#!/bin/sh
# End-to-end test: a real academy backend, a real headless Ghidra running the
# built extension, and requests made through the academy's HTTP API.
#
#   scripts/e2e.sh
#
# Needs: GHIDRA_INSTALL_DIR (default ~/ghidra_12.1.2_PUBLIC), the academy repo
# at ACADEMY_BACKEND (default ~/lowlevelacademy/backend) with its venv and its
# local sqlite_test_settings.py, and cc. Everything it creates (database,
# Ghidra settings, projects) is under a temporary folder; your own Ghidra
# settings and academy login are not touched.
#
# It checks that:
#   - the plugin signs in with a CLI token and reports a course binary (vault)
#   - program_info, function_at and functions answer with the right values
#   - goto is refused headless (no listing to move)
#   - a program that isn't a course binary is reported as {course: false} and
#     every request about it is refused with not_course_binary
set -eu

GHIDRA=${GHIDRA_INSTALL_DIR:-$HOME/ghidra_12.1.2_PUBLIC}
BACKEND=${ACADEMY_BACKEND:-$HOME/lowlevelacademy/backend}
PORT=${E2E_PORT:-18777}
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d)
PIDS=""
cleanup() {
	for p in $PIDS; do kill -- "$p" 2>/dev/null || true; done
	rm -rf "$WORK"
}
trap cleanup EXIT

ZIP=$(ls -t "$HERE"/dist/*AcademyGhidra.zip 2>/dev/null | head -1 || true)
[ -n "$ZIP" ] || { echo "build first: GHIDRA_INSTALL_DIR=$GHIDRA ./gradlew" >&2; exit 1; }
VAULT="$BACKEND/content/courses/intro-to-ghidra/files/vault"

echo "==> backend on 127.0.0.1:$PORT"
cat > "$WORK/e2e_settings.py" <<EOF
from sqlite_test_settings import *  # noqa
DATABASES = {"default": {"ENGINE": "django.db.backends.sqlite3", "NAME": "$WORK/db.sqlite3"}}
ALLOWED_HOSTS = ["*"]
EOF
export PYTHONPATH="$BACKEND:$WORK" DJANGO_SETTINGS_MODULE=e2e_settings DEBUG=True LOG_DIR="$WORK/logs"
cd "$BACKEND"
venv/bin/python manage.py migrate --run-syncdb -v 0 >/dev/null
venv/bin/python - > "$WORK/creds" <<'EOF'
import django
django.setup()
from django.contrib.auth.models import User
from django.contrib.sessions.backends.db import SessionStore
from accounts.models import Profile
from cli.models import CLIToken
user = User.objects.create_user("ghidra-e2e", "e2e@example.com", "x")
profile = Profile.objects.create(user=user, email=user.email)
_, token = CLIToken.issue(profile, name="e2e")
s = SessionStore()
s["_auth_user_id"] = str(user.pk)
s["_auth_user_backend"] = "django.contrib.auth.backends.ModelBackend"
s["_auth_user_hash"] = user.get_session_auth_hash()
s["uid"] = user.pk
s.create()
print(token, s.session_key)
EOF
read -r TOKEN SESSION < "$WORK/creds"
venv/bin/uvicorn backend.asgi:application --host 127.0.0.1 --port "$PORT" --log-level warning > "$WORK/uvicorn.log" 2>&1 &
PIDS="$PIDS $!"
for _ in $(seq 1 40); do curl -s -o /dev/null "http://127.0.0.1:$PORT/api/ghidra/status/" && break; sleep 0.25; done

api() { # api GET|POST path [json]
	# A session cookie plus Django's CSRF pair (any value, the same in both), as the browser sends.
	curl -s -X "$1" -H "Cookie: sessionid=$SESSION; X-CSRFToken=e2ecsrfe2ecsrfe2ecsrfe2ecsrfe2ec" \
		-H "X-CSRFToken: e2ecsrfe2ecsrfe2ecsrfe2ecsrfe2ec" -H "Content-Type: application/json" \
		${3:+-d "$3"} "http://127.0.0.1:$PORT$2"
}
field() { python3 -c "import sys,json; d=json.load(sys.stdin); print(eval(sys.argv[1], {}, {'d': d}))" "$1"; }
fail() { echo "FAIL: $*" >&2; echo "--- ghidra:" >&2; tail -20 "$WORK/ghidra.log" >&2; echo "--- backend:" >&2; tail -20 "$WORK/uvicorn.log" >&2; exit 1; }

echo "==> headless Ghidra with the extension"
export XDG_CONFIG_HOME="$WORK/xdg" XDG_CACHE_HOME="$WORK/cache" ACADEMY_CONFIG="$WORK/academy.json"
mkdir -p "$XDG_CONFIG_HOME/ghidra" "$WORK/projects"
printf '{"api_url":"http://127.0.0.1:%s","token":"%s","username":"ghidra-e2e"}\n' "$PORT" "$TOKEN" > "$ACADEMY_CONFIG"
# With XDG_CONFIG_HOME set, Ghidra keeps its settings in <user>-ghidra there.
EXT_DIR="$XDG_CONFIG_HOME/$(id -un)-ghidra/$(basename "$GHIDRA")/Extensions"
mkdir -p "$EXT_DIR"
unzip -q "$ZIP" -d "$EXT_DIR"

headless() { # headless <binary> <seconds>
	# In its own session, so killing the group stops Java too, not just the launcher script.
	ACADEMY_HEADLESS_SECONDS=$2 setsid "$GHIDRA/support/analyzeHeadless" "$WORK/projects" "e2e$(date +%s%N)" \
		-import "$1" -postScript AcademyConnect.java -deleteProject > "$WORK/ghidra.log" 2>&1 &
	GHIDRA_PID=$!
	PIDS="$PIDS -$GHIDRA_PID"
}
wait_connected() {
	for _ in $(seq 1 240); do
		s=$(api GET /api/ghidra/status/)
		if [ "$(echo "$s" | field "d['connected'] and d['program'] is not None")" = True ]; then echo "$s"; return; fi
		sleep 0.5
	done
	fail "Ghidra never connected with a program open"
}

headless "$VAULT" 120
STATUS=$(wait_connected)
echo "    status: $STATUS"
[ "$(echo "$STATUS" | field "d['program']['course'], d['program']['name']")" = "(True, 'vault')" ] || fail "vault not reported as a course binary"

INFO=$(api POST /api/ghidra/request/ '{"command":"program_info"}')
echo "    program_info: $INFO"
[ "$(echo "$INFO" | field "d['result']['image_base']")" = 0x100000 ] || fail "program_info"
[ "$(echo "$INFO" | field "d['result']['sha256']")" = "$(sha256sum "$VAULT" | cut -d' ' -f1)" ] || fail "sha256"

# check_pin is at offset 0x128a in vault (see the find-main lab).
AT=$(api POST /api/ghidra/request/ '{"command":"function_at","args":{"offset":4746}}')
echo "    function_at 0x128a: $AT"
[ "$(echo "$AT" | field "d['result']['entry'], d['result']['user_named']")" = "(4746, False)" ] || fail "function_at"

FNS=$(api POST /api/ghidra/request/ '{"command":"functions"}')
[ "$(echo "$FNS" | field "any(f['entry'] == 0x12dc for f in d['result']['functions'])")" = True ] || fail "functions lacks main at 0x12dc"
echo "    functions: $(echo "$FNS" | field "len(d['result']['functions'])") functions"

GOTO=$(api POST /api/ghidra/request/ '{"command":"goto","args":{"offset":4746}}')
echo "    goto (headless): $GOTO"
[ "$(echo "$GOTO" | field "d['code']")" = no_ui ] || fail "goto should be refused headless"

BAD=$(api POST /api/ghidra/request/ '{"command":"function_at","args":{"offset":"0x128a"}}')
[ "$(echo "$BAD" | field "d['code']")" = bad_args ] || fail "a string offset should be bad_args"

kill -- -"$GHIDRA_PID" 2>/dev/null || true
gone=no
for _ in $(seq 1 40); do
	[ "$(api GET /api/ghidra/status/ | field "d['connected']")" = False ] && { gone=yes; break; }
	sleep 0.5
done
[ $gone = yes ] || fail "the first Ghidra still shows as connected after it stopped"
echo "    disconnected once Ghidra stopped"

echo "==> a program that isn't a course binary"
printf 'int main(void){return 7;}\n' > "$WORK/mine.c"
cc -o "$WORK/private-tool" "$WORK/mine.c"
headless "$WORK/private-tool" 120
STATUS=$(wait_connected)
echo "    status: $STATUS"
[ "$(echo "$STATUS" | field "d['program']")" = "{'course': False}" ] || fail "a private program leaked details"
for cmd in program_info functions; do
	R=$(api POST /api/ghidra/request/ "{\"command\":\"$cmd\"}")
	[ "$(echo "$R" | field "d['code']")" = not_course_binary ] || fail "$cmd answered about a private program: $R"
done
echo "    every request refused: not_course_binary"

echo "OK"
