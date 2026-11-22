#!/usr/bin/env python3
"""
Compare user-assigned tags vs CLIP classifications.
Shows mismatches to decide if fine-tuning is needed.

Usage: python check.py
"""

import database


def main():
    session = database.Session()

    results = (
        session.query(database.Reel, database.Classification)
        .join(database.Classification, database.Reel.id == database.Classification.reel_id)
        .all()
    )

    if not results:
        print("No classifications yet. Run: python classify.py")
        session.close()
        return

    total = len(results)
    mismatches = []

    for reel, clf in results:
        if reel.tag != clf.clip_label:
            mismatches.append((reel.id, reel.tag, clf.clip_label, clf.confidence))

    match_rate = (total - len(mismatches)) / total * 100

    print(f"Total classified: {total}")
    print(f"Matches: {total - len(mismatches)}")
    print(f"Mismatches: {len(mismatches)}")
    print(f"Accuracy: {match_rate:.1f}%")

    if mismatches:
        print(f"\n{'ID':<6} {'Your tag':<15} {'CLIP says':<15} {'Confidence'}")
        print("-" * 55)
        for rid, tag, clip, conf in mismatches:
            print(f"{rid:<6} {tag:<15} {clip:<15} {conf:.0%}")

        if match_rate < 80:
            print("\n→ Accuracy below 80%. Fine-tuning would help.")
            print("  Collect ~50 labeled images per category, then train")
            print("  a LogisticRegression on CLIP vectors (see README).")
        else:
            print("\n→ Accuracy looks fine. CLIP zero-shot is working.")

    session.close()


if __name__ == "__main__":
    main()
