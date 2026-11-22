#!/usr/bin/env bash
# Login health-check for the reels sorter.
#
# Verifies the IG session actually works WITHOUT touching anything:
#   - checks .env config exists
#   - logs in via session.json (or IG_SESSIONID fallback)
#   - confirms the read_from account is resolvable
#
# Usage:
#   ./health.sh              # human-readable output
#   ./health.sh --quiet      # exit code only (0 = OK, 1 = FAIL) — for cron/monitors
#
# Suggested cron check (alerts if session dies):
#   0 9 * * * /path/to/reelvault/health.sh --quiet || echo "IG session expired" | mail -s "reels health" you@example.com

set -uo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
QUIET=0
[[ "${1:-}" == "--quiet" ]] && QUIET=1

say() { [[ $QUIET -eq 0 ]] && echo "$@"; return 0; }

# --- pick a python that has the deps ---
if [[ -x "$DIR/.venv/bin/python" ]]; then
    PY="$DIR/.venv/bin/python"
elif command -v uv >/dev/null 2>&1; then
    PY=(uv run --no-sync python)
else
    say "FAIL: no .venv and no uv found"
    exit 1
fi

# run the check inside one python process
if [[ -n "${PY+x}" && "${PY[0]:-}" == "uv" ]]; then
    RUN=("${PY[@]}")
else
    RUN=("$PY")
fi

OUT=$("${RUN[@]}" - "$DIR" 2>&1 <<'PYEOF'
import os, sys
from pathlib import Path

DIR = Path(sys.argv[1])
sys.path.insert(0, str(DIR))

# --- load config ---
env_file = DIR / ".env"
if not env_file.exists():
    print("FAIL: no .env found")
    sys.exit(1)

try:
    from dotenv import load_dotenv
    load_dotenv(env_file)
except ImportError:
    print("FAIL: python-dotenv not installed")
    sys.exit(1)

user = os.getenv("IG_USERNAME", "")
read_from = os.getenv("IG_READ_FROM", "")
sessionid = os.getenv("IG_SESSIONID", "")
session_file = DIR / "session.json"

if not user:
    print("FAIL: IG_USERNAME not set in .env")
    sys.exit(1)
if not session_file.exists() and not sessionid:
    print("FAIL: no session.json and no IG_SESSIONID — nothing to log in with")
    sys.exit(1)

# --- login exactly like main.py does ---
from instagrapi import Client

cl = Client()
cl.delay_range = [1, 3]

try:
    if session_file.exists():
        cl.load_settings(str(session_file))
        cl.login(user, os.getenv("IG_PASSWORD") or "")
    elif sessionid:
        cl.login_by_sessionid(sessionid)
        cl.account_info()
        cl.dump_settings(str(session_file))
except Exception as e:
    print(f"FAIL: login failed: {e}")
    sys.exit(1)

try:
    me = cl.account_info()
except Exception as e:
    print(f"FAIL: session accepted but account check failed: {e}")
    sys.exit(1)

print(f"OK: logged in as {me.username}")

if read_from:
    try:
        pk = cl.user_id_from_username(read_from)
        print(f"OK: can resolve @{read_from} (pk {pk})")
    except Exception as e:
        print(f"WARN: logged in but cannot resolve @{read_from}: {e}")
        sys.exit(1)

sys.exit(0)
PYEOF
)
STATUS=$?

# normalize the case where python itself didn't run
if [[ ! -x "$DIR/.venv/bin/python" ]] && ! command -v uv >/dev/null 2>&1; then
    STATUS=1
fi

# show details unless --quiet
[[ $QUIET -eq 0 ]] && echo "$OUT"

if [[ $STATUS -eq 0 ]]; then
    say "health check: PASS"
else
    say "health check: FAIL"
fi
exit $STATUS
