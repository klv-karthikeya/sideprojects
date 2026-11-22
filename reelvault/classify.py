#!/usr/bin/env python3
"""
Run CLIP classification on all downloaded reels that don't have a classification yet.

For videos: extracts frames every 5 seconds, runs CLIP on each,
averages the scores. The dominant subject across frames wins.

Usage: python classify.py
"""

import json
import subprocess
import tempfile
from pathlib import Path

from PIL import Image
from transformers import CLIPProcessor, CLIPModel

import database

CATEGORIES_FILE = Path(__file__).parent / "categories.json"
FRAME_INTERVAL = 5  # extract one frame every N seconds


def load_categories():
    with open(CATEGORIES_FILE) as f:
        return json.load(f)["categories"]


def extract_frames(video_path):
    """Extract frames every FRAME_INTERVAL seconds. Returns list of PIL Images."""
    tmpdir = Path(tempfile.mkdtemp())
    subprocess.run(
        ["ffmpeg", "-i", str(video_path), "-vf", f"fps=1/{FRAME_INTERVAL}",
         "-q:v", "2", str(tmpdir / "frame_%03d.jpg")],
        capture_output=True,
    )
    frames = sorted(tmpdir.glob("frame_*.jpg"))
    if not frames:
        # Fallback: just grab the first frame
        single = tmpdir / "frame.jpg"
        subprocess.run(
            ["ffmpeg", "-i", str(video_path), "-vframes", "1", "-q:v", "2", str(single)],
            capture_output=True,
        )
        if single.exists():
            frames = [single]
    return [Image.open(f) for f in frames]


def classify_images(model, processor, images, prompts, categories):
    """Run CLIP on one or more images, average scores, return best label + confidence."""
    import torch
    all_probs = []
    for image in images:
        inputs = processor(text=prompts, images=image, return_tensors="pt", padding=True)
        outputs = model(**inputs)
        probs = outputs.logits_per_image.softmax(dim=1)[0]
        all_probs.append(probs)

    avg = torch.stack(all_probs).mean(dim=0)
    best_idx = avg.argmax().item()
    return categories[best_idx], avg[best_idx].item()


def main():
    session = database.Session()
    categories = load_categories()

    classified_ids = {c.reel_id for c in session.query(database.Classification.reel_id).all()}
    unclassified = session.query(database.Reel).filter(database.Reel.id.notin_(classified_ids)).all()

    if not unclassified:
        print("Nothing to classify.")
        session.close()
        return

    print("Loading CLIP model...")
    model = CLIPModel.from_pretrained("openai/clip-vit-base-patch32")
    processor = CLIPProcessor.from_pretrained("openai/clip-vit-base-patch32")
    prompts = [f"a {cat} video" for cat in categories]

    for reel in unclassified:
        fp = reel.file_path
        if not fp or not Path(fp).exists():
            print(f"  skip reel {reel.id} — file missing: {fp}")
            continue

        # Try opening as image first (thumbnails), fall back to video frame extraction
        try:
            images = [Image.open(fp)]
        except Exception:
            images = extract_frames(fp)

        if not images:
            print(f"  skip reel {reel.id} — can't extract frames")
            continue

        label, conf = classify_images(model, processor, images, prompts, categories)

        session.add(database.Classification(
            reel_id=reel.id,
            clip_label=label,
            confidence=conf,
        ))
        session.commit()
        print(f"  reel {reel.id}: tag={reel.tag} clip={label} ({conf:.0%}) [{len(images)} frames]")

    session.close()
    print("Classification done.")


if __name__ == "__main__":
    main()
