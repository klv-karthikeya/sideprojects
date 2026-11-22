#!/usr/bin/env python3
"""
Instagram DM reel sorter.

Workflow:
  1. Login to IG sub account, pull DMs
  2. Find shared reels with a text tag (category) sent in the same thread
  3. Download via yt-dlp workers into category folders
  4. Store metadata in SQLite

Usage:
  python main.py              # pull new DMs and download
  python main.py --manual     # old-style manual URL + category input
"""

import argparse
import json
import os
import re
import subprocess
import tempfile
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import yt_dlp
from dotenv import load_dotenv

import database

load_dotenv(Path(__file__).parent / ".env")

MAX_WORKERS = int(os.getenv("MAX_WORKERS", "3"))
DOWNLOAD_DIR = os.getenv("DOWNLOAD_DIR", "/Dmp/reels")
IG_USERNAME = os.getenv("IG_USERNAME", "")
IG_PASSWORD = os.getenv("IG_PASSWORD", "")
IG_SESSIONID = os.getenv("IG_SESSIONID", "")  # fallback login method
IG_READ_FROM = os.getenv("IG_READ_FROM", "")  # only read DMs from this user
SESSION_FILE = Path(os.getenv("SESSION_FILE", str(Path(__file__).parent / "session.json")))
CATEGORIES_FILE = Path(__file__).parent / "categories.json"
CATEGORIES = []
ALIASES = {}

db = database.DBWriter()


def load_categories():
    global CATEGORIES, ALIASES
    with open(CATEGORIES_FILE) as f:
        data = json.load(f)
    CATEGORIES = data["categories"]
    ALIASES = data.get("aliases", {})
    return CATEGORIES


def resolve_tag(text):
    """Normalize a DM text message into a category name via aliases, or None."""
    if not text:
        return None
    t = text.strip().lower()
    if t in ALIASES:
        return ALIASES[t]
    return t if t in CATEGORIES else None


def ensure_category_folder(category):
    folder = os.path.join(DOWNLOAD_DIR, category)
    os.makedirs(folder, exist_ok=True)
    return folder


def get_or_create_user(session, ig_user_id, username):
    user = session.query(database.User).filter_by(ig_user_id=str(ig_user_id)).first()
    if not user:
        user = database.User(ig_user_id=str(ig_user_id), username=username)
        session.add(user)
        session.commit()
    return user


def extract_metadata(info):
    """Pull every useful field from yt-dlp info dict."""
    # Music: yt-dlp puts it in 'track' and 'artist', or sometimes in 'music' list
    track = info.get("track") or ""
    artist = info.get("artist") or ""
    if not track and "music" in info:
        # Some extractors nest it
        music = info["music"]
        if isinstance(music, list) and music:
            track = music[0].get("track", "")
            artist = music[0].get("artist", "")

    hashtags = info.get("tags") or []

    return {
        "title": info.get("title"),
        "description": info.get("description"),
        "uploader": info.get("uploader") or info.get("channel"),
        "uploader_id": info.get("uploader_id") or info.get("channel_id"),
        "duration": info.get("duration"),
        "view_count": info.get("view_count"),
        "like_count": info.get("like_count"),
        "comment_count": info.get("comment_count"),
        "music_track": track,
        "music_artist": artist,
        "thumbnail_url": info.get("thumbnail"),
        "hashtags": json.dumps(hashtags),
        "upload_date": info.get("upload_date"),
        "raw_metadata": json.dumps({
            k: v for k, v in info.items()
            if isinstance(v, (str, int, float, bool, list, type(None)))
        }),
    }


def download_reel(url, category, user_db_id, ig_media_id):
    folder = ensure_category_folder(category)
    reel_uuid = str(uuid.uuid4())
    file_path = os.path.join(folder, reel_uuid)

    try:
        with yt_dlp.YoutubeDL({"outtmpl": file_path, "quiet": True}) as ydl:
            info = ydl.extract_info(url, download=True)

        actual = next(Path(folder).glob(f"{reel_uuid}*"), file_path)
        meta = extract_metadata(info)

        db.add(database.Reel(
            ig_media_id=ig_media_id,
            user_id=user_db_id,
            tag=category,
            url=url,
            file_path=str(actual),
            **meta,
        ))
        print(f"  downloaded → {category}/{actual.name if isinstance(actual, Path) else reel_uuid}")
    except Exception as e:
        print(f"  download failed ({url}): {e}")


def pull_dms():
    """Pull DMs from Instagram, match reels with tags, download."""
    from instagrapi import Client

    categories = load_categories()
    cl = Client()
    cl.delay_range = [1, 3]
    cl.delay_range = [1, 3]

    if SESSION_FILE.exists():
        cl.load_settings(str(SESSION_FILE))
        cl.login(IG_USERNAME, IG_PASSWORD)
    elif IG_SESSIONID:
        # 2FA-protected accounts: reuse a browser session instead of
        # password login (which gets challenged with needs_upgrade).
        print(f"  logging in with IG_SESSIONID as {IG_USERNAME}...")
        cl.login_by_sessionid(IG_SESSIONID)
        cl.account_info()  # verify the session is live
        cl.dump_settings(str(SESSION_FILE))
    else:
        cl.login(IG_USERNAME, IG_PASSWORD)
        cl.dump_settings(str(SESSION_FILE))

    session = database.Session()

    # Track already-downloaded media IDs to skip duplicates
    existing = {r.ig_media_id for r in session.query(database.Reel.ig_media_id).all()}

    if not IG_READ_FROM:
        print("Set IG_READ_FROM in .env to the username you want to read DMs from.")
        return

    # Find the one thread with the target user
    target_user_id = cl.user_id_from_username(IG_READ_FROM)
    threads = cl.direct_threads(amount=20)
    target_thread = None
    for t in threads:
        if any(u.pk == target_user_id for u in t.users):
            target_thread = t
            break

    if not target_thread:
        print(f"No DM thread found with @{IG_READ_FROM}")
        return

    tasks = []
    messages = target_thread.messages or []

    # Walk messages looking for reel shares.
    # Instagram now sends reels as `xma_clip` (with an xma_share payload);
    # older shares still come through as `media_share`. Handle both.
    for i, msg in enumerate(messages):
        media_id = None
        url = None

        if msg.media_share:
            media_id = str(msg.media_share.pk)
            url = msg.media_share.video_url or msg.media_share.thumbnail_url
        elif msg.item_type == "xma_clip" and msg.xma_share:
            xma = msg.xma_share
            # Reel page URL, e.g. https://www.instagram.com/reel/DdrMPShTkX1/
            url = xma.video_url
            # Derive a stable media id from the /reel/<code>/ URL if no pk
            m = re.search(r"/reel(s|/tv)?/([A-Za-z0-9_-]+)", url or "")
            media_id = m.group(2) if m else str(msg.id)

        if not media_id or not url:
            continue

        if media_id in existing:
            continue

        # Look for a tag: the text message right before or after this reel
        tag = None
        for neighbor in messages[max(0, i - 2):i + 3]:
            tag = resolve_tag(neighbor.text)
            if tag:
                break

        if not tag:
            print(f"  skipping reel {media_id} — no matching tag in nearby messages")
            continue

        user = get_or_create_user(session, str(target_user_id), IG_READ_FROM)
        tasks.append((str(url), tag, user.id, media_id))
        existing.add(media_id)

    session.close()

    if not tasks:
        print("No new tagged reels found.")
        return

    print(f"Downloading {len(tasks)} reels with {MAX_WORKERS} workers...")
    with ThreadPoolExecutor(max_workers=MAX_WORKERS) as pool:
        for url, tag, uid, mid in tasks:
            pool.submit(download_reel, url, tag, uid, mid)

    db.join()
    print("Downloads done. Running classification...")
    classify_new_reels(CATEGORIES)
    print("Done.")


def extract_video_frames(video_path, interval=5):
    """Extract one frame every `interval` seconds. Returns list of PIL Images."""
    from PIL import Image
    tmpdir = Path(tempfile.mkdtemp())
    subprocess.run(
        ["ffmpeg", "-i", str(video_path), "-vf", f"fps=1/{interval}",
         "-q:v", "2", str(tmpdir / "frame_%03d.jpg")],
        capture_output=True,
    )
    frames = sorted(tmpdir.glob("frame_*.jpg"))
    if not frames:
        single = tmpdir / "frame.jpg"
        subprocess.run(
            ["ffmpeg", "-i", str(video_path), "-vframes", "1", "-q:v", "2", str(single)],
            capture_output=True,
        )
        if single.exists():
            frames = [single]
    return [Image.open(f) for f in frames]


def classify_new_reels(categories):
    """Run X-CLIP on all reels that don't have a classification yet."""
    from PIL import Image
    from transformers import AutoProcessor, AutoModel
    import torch

    session = database.Session()
    classified_ids = {c.reel_id for c in session.query(database.Classification.reel_id).all()}
    unclassified = session.query(database.Reel).filter(database.Reel.id.notin_(classified_ids)).all()

    if not unclassified:
        print("  nothing new to classify.")
        session.close()
        return

    print(f"  loading X-CLIP model...")
    model = AutoModel.from_pretrained("microsoft/xclip-base-patch32")
    processor = AutoProcessor.from_pretrained("microsoft/xclip-base-patch32")
    prompts = [f"a {cat} video" for cat in categories]

    for reel in unclassified:
        fp = reel.file_path
        if not fp or not Path(fp).exists():
            print(f"  skip reel {reel.id} — file missing")
            continue

        # Try as image first, fall back to video frame extraction
        try:
            frames = [Image.open(fp)]
        except Exception:
            frames = extract_video_frames(fp)

        if not frames:
            print(f"  skip reel {reel.id} — can't read frames")
            continue

        # X-CLIP expects exactly 8 frames; pad or sample to 8
        if len(frames) >= 8:
            step = len(frames) / 8
            frames = [frames[int(i * step)] for i in range(8)]
        else:
            while len(frames) < 8:
                frames.append(frames[-1])

        inputs = processor(text=prompts, videos=[frames], return_tensors="pt", padding=True)
        outputs = model(**inputs)
        probs = outputs.logits_per_video.softmax(dim=1)[0]

        best_idx = probs.argmax().item()
        best_label = categories[best_idx]
        best_conf = probs[best_idx].item()

        session.add(database.Classification(
            reel_id=reel.id,
            clip_label=best_label,
            confidence=best_conf,
        ))
        session.commit()
        print(f"  reel {reel.id}: tag={reel.tag} xclip={best_label} ({best_conf:.0%})")

    session.close()


def manual_mode():
    """Original interactive mode — paste URL, pick category."""
    categories = load_categories()

    while True:
        for i, cat in enumerate(categories, 1):
            print(f"  {i}. {cat}")
        print("  q. quit")

        url = input("\nURL: ").strip()
        if url.lower() == "q":
            db.join()
            print("Done.")
            break

        try:
            choice = int(input("Category #: ").strip())
            tag = categories[choice - 1]
        except (ValueError, IndexError):
            print("Invalid choice.")
            continue

        download_reel(url, tag, user_db_id=None, ig_media_id=str(uuid.uuid4()))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--manual", action="store_true", help="Manual URL input mode")
    args = parser.parse_args()

    if args.manual:
        manual_mode()
    else:
        pull_dms()
