FROM python:3.12-slim

# ffmpeg: required for frame extraction (classification)
# git/curl: needed by some yt-dlp extractors / debugging
RUN apt-get update && \
    apt-get install -y --no-install-recommends ffmpeg git && \
    rm -rf /var/lib/apt/lists/*

# Install uv for fast dependency management
COPY --from=ghcr.io/astral-sh/uv:latest /uv /uvx /bin/

WORKDIR /app

# Copy dependency manifest first for better layer caching
COPY pyproject.toml uv.lock ./

# Install deps (incl. torch/transformers) into a local .venv
RUN uv sync --frozen --no-dev --no-install-project

# Copy application code
COPY main.py database.py classify.py run.py categories.json ./

# Create non-root user and writable dirs
RUN useradd -m -u 1000 reels && \
    mkdir -p /data /downloads && \
    chown -R reels:reels /app /data /downloads
USER reels

# Persist DB, downloads and session across container rebuilds
VOLUME ["/data", "/downloads"]

ENV DATABASE_URL="sqlite:////data/reels.db" \
    DOWNLOAD_DIR="/downloads" \
    TZ="UTC"

# Healthcheck: python can import the app and hit the DB
HEALTHCHECK --interval=5m --timeout=10s --start-period=30s \
    CMD uv run --no-sync python -c "import database" || exit 1

# Foreground scheduler (run.py without --bg). It schedules main.py
# per SCHEDULE / SCHEDULE_TIME from the mounted .env.
CMD ["uv", "run", "--no-sync", "python", "run.py"]
