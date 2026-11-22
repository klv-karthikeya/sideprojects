#!/usr/bin/env python3
"""Deep login diagnostic: fresh client, 3.0.14, both login flows."""
import os, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from dotenv import load_dotenv

DIR = Path(__file__).parent
load_dotenv(DIR / ".env")

IG_USERNAME = os.getenv("IG_USERNAME", "")
IG_PASSWORD = os.getenv("IG_PASSWORD", "")

from instagrapi import Client

print("python instagrapi version:", __import__("instagrapi").__version__)

cl = Client()
print("device_settings:", {k: cl.device_settings.get(k) for k in ("model", "app_version", "version_code")})
print("user_agent:", cl.user_agent[:120], "...")

print("\n--- attempt 1: cl.login() (CAA flow) ---")
try:
    cl.login(IG_USERNAME, IG_PASSWORD)
    print("CAA LOGIN OK")
    sys.exit(0)
except Exception as e:
    print("CAA failed:", type(e).__name__, str(e)[:200])
    print("last_json:", getattr(cl, "last_json", {}))

print("\n--- attempt 2: cl.login_legacy() ---")
try:
    cl2 = Client()
    cl2.delay_range = [1, 3]
    cl2.login_legacy(IG_USERNAME, IG_PASSWORD)
    print("LEGACY LOGIN OK")
except Exception as e:
    print("LEGACY failed:", type(e).__name__, str(e)[:200])
