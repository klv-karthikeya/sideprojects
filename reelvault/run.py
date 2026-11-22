#!/usr/bin/env python3
"""
Background scheduler for the Instagram reel sorter.

Fire and forget:
  python run.py          # runs in foreground (for testing)
  python run.py --bg     # daemonizes into background, prints PID, exits

Reads SCHEDULE and SCHEDULE_TIME from .env to decide when to run.
Logs to run.log next to this file.
PID written to run.pid so you can stop it later: kill $(cat run.pid)
"""

import argparse
import logging
import os
import signal
import subprocess
import sys
import time
from datetime import datetime, timedelta
from pathlib import Path

from dotenv import load_dotenv

DIR = Path(__file__).parent
load_dotenv(DIR / ".env")

SCHEDULE = os.getenv("SCHEDULE", "daily")
SCHEDULE_TIME = os.getenv("SCHEDULE_TIME", "00:00")
PID_FILE = DIR / "run.pid"
LOG_FILE = DIR / "run.log"
PYTHON = sys.executable


def setup_logging():
    logging.basicConfig(
        filename=str(LOG_FILE),
        format="%(asctime)s  %(message)s",
        datefmt="%Y-%m-%d %H:%M:%S",
        level=logging.INFO,
    )
    logging.getLogger().addHandler(logging.StreamHandler())


def next_run_time():
    """Calculate the next scheduled run time from now."""
    hour, minute = map(int, SCHEDULE_TIME.split(":"))
    now = datetime.now()
    target = now.replace(hour=hour, minute=minute, second=0, microsecond=0)

    if target <= now:
        if SCHEDULE == "weekly":
            days_ahead = 7 - now.weekday()  # next Monday
            if days_ahead == 0:
                days_ahead = 7
            target += timedelta(days=days_ahead)
        else:
            target += timedelta(days=1)
    elif SCHEDULE == "weekly" and now.weekday() != 0:
        days_ahead = (7 - now.weekday()) % 7
        target = now.replace(hour=hour, minute=minute, second=0, microsecond=0) + timedelta(days=days_ahead)

    return target


def run_job():
    """Run main.py (downloads + X-CLIP classification in one shot)."""
    logging.info("=== job started ===")
    try:
        subprocess.run(["uv", "run", "--project", str(DIR), PYTHON, str(DIR / "main.py")], cwd=str(DIR), timeout=600)
        logging.info("main.py done")
    except Exception as e:
        logging.error(f"main.py failed: {e}")
    logging.info("=== job finished ===")


def cleanup(_sig, _frame):
    logging.info("stopping scheduler")
    PID_FILE.unlink(missing_ok=True)
    sys.exit(0)


def scheduler_loop():
    setup_logging()
    signal.signal(signal.SIGTERM, cleanup)
    signal.signal(signal.SIGINT, cleanup)

    PID_FILE.write_text(str(os.getpid()))
    logging.info(f"scheduler started (pid={os.getpid()}, schedule={SCHEDULE} at {SCHEDULE_TIME})")

    while True:
        target = next_run_time()
        wait = (target - datetime.now()).total_seconds()
        logging.info(f"next run: {target.strftime('%Y-%m-%d %H:%M')} (in {wait/3600:.1f}h)")
        time.sleep(max(wait, 0))
        run_job()


def daemonize():
    """Fork into background, write PID, return to caller."""
    pid = os.fork()
    if pid > 0:
        print(f"scheduler running in background (pid={pid})")
        print(f"  log:  {LOG_FILE}")
        print(f"  stop: kill $(cat {PID_FILE})")
        sys.exit(0)

    os.setsid()
    # Redirect stdio to /dev/null so the terminal is free
    devnull = os.open(os.devnull, os.O_RDWR)
    os.dup2(devnull, 0)
    os.dup2(devnull, 1)
    os.dup2(devnull, 2)
    os.close(devnull)

    scheduler_loop()


if __name__ == "__main__":
    # Kill any existing scheduler first
    if PID_FILE.exists():
        old_pid = int(PID_FILE.read_text().strip())
        try:
            os.kill(old_pid, signal.SIGTERM)
            logging.info(f"killed old scheduler (pid={old_pid})")
        except ProcessLookupError:
            pass
        PID_FILE.unlink(missing_ok=True)

    parser = argparse.ArgumentParser()
    parser.add_argument("--bg", action="store_true", help="daemonize into background")
    args = parser.parse_args()

    if args.bg:
        daemonize()
    else:
        scheduler_loop()
