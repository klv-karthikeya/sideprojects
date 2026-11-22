#!/usr/bin/env bash
# Cron-friendly wrapper for the Instagram reel sorter.
#
# Install as a cron job (runs daily at midnight):
#   crontab -e
#   0 0 * * * /path/to/reelvault/run.sh
#
# Or run manually:
#   ./run.sh

set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
LOG="$DIR/run.log"

echo "=== $(date '+%Y-%m-%d %H:%M:%S') ===" >> "$LOG"

# Pull DMs, download tagged reels, run X-CLIP classification
uv run --project "$DIR" python "$DIR/main.py" >> "$LOG" 2>&1

echo "--- done ---" >> "$LOG"
