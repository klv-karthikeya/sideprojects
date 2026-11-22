#!/usr/bin/env python3
"""One-shot diagnostic: test each link of the DM-pull chain, print where it stops."""
import os, sys, traceback
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from dotenv import load_dotenv

DIR = Path(__file__).parent
load_dotenv(DIR / ".env")

IG_USERNAME = os.getenv("IG_USERNAME", "")
IG_PASSWORD = os.getenv("IG_PASSWORD", "")
IG_READ_FROM = os.getenv("IG_READ_FROM", "")
SESSION_FILE = DIR / "session.json"

print(f"step 0 | config: username={IG_USERNAME!r}, read_from={IG_READ_FROM!r}")
if not (IG_USERNAME and IG_PASSWORD and IG_READ_FROM):
    print("STOP: missing .env values")
    sys.exit(1)

print("step 1 | importing instagrapi...")
from instagrapi import Client

cl = Client()
cl.delay_range = [1, 3]

print("step 2 | logging in as", IG_USERNAME, "...")
IG_SESSIONID = os.getenv("IG_SESSIONID", "")
try:
    if SESSION_FILE.exists():
        print("  (using saved session.json)")
        cl.load_settings(str(SESSION_FILE))
        cl.login(IG_USERNAME, IG_PASSWORD)
    elif IG_SESSIONID:
        print("  (using IG_SESSIONID from .env)")
        cl.login_by_sessionid(IG_SESSIONID)
        cl.account_info()
        cl.dump_settings(str(SESSION_FILE))
        print("  LOGIN OK via sessionid — logged in as", cl.username)
    else:
        cl.login(IG_USERNAME, IG_PASSWORD)
        cl.dump_settings(str(SESSION_FILE))
        print("  (fresh login, session saved to session.json)")
    me = cl.account_info()
    print("  LOGIN OK — logged in as", me.username)
except Exception as e:
    print("  LOGIN FAILED:", str(e)[:300])
    traceback.print_exc()
    sys.exit(2)

print("step 3 | resolving@", IG_READ_FROM, "...")
try:
    target_user_id = cl.user_id_from_username(IG_READ_FROM)
    print("  RESOLVED — user pk:", target_user_id)
except Exception as e:
    print("  RESOLVE FAILED:", str(e)[:300])
    sys.exit(3)

print("step 4 | fetching DM threads...")
try:
    threads = cl.direct_threads(amount=20)
    print("  got", len(threads), "threads")
    hit = None
    for t in threads:
        users = [u.username for u in (t.users or [])]
        if IG_READ_FROM in users:
            hit = t
            print(f"  MATCH: thread {t.id} with {users}, messages: {len(t.messages or [])}")
    if not hit:
        print(f"  no thread with @{IG_READ_FROM} in the {len(threads)} threads fetched")
        print("  (try increasing amount, or have your main account send a fresh reel DM)")
    total_shares = 0
    for t in threads:
        for m in (t.messages or []):
            if m.media_share:
                total_shares += 1
    print("  media-share messages across all fetched threads:", total_shares)
except Exception as e:
    print("  THREADS FAILED:", str(e)[:300])
    sys.exit(4)

print("ALL LINKS OK — run `uv run main.py` to pull and download.")
