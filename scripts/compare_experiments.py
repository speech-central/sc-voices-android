#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare matched TTSBenchmark Versions serial runs without printing corpus text."""
import argparse
from collections import Counter
import json
import math
from pathlib import Path
from statistics import median


def summarize(engine, rounds):
    if engine.get("timeouts"):
        raise ValueError("timeouts present")
    passes = [p for p in engine["execution"] if p["test"] == "Serial"]
    rows = [r for r in engine["requests"] if r["test"] == "Serial"]
    expected = set(range(1, rounds + 1))
    if (not rows or len(passes) != rounds or {p["pass"] for p in passes} != expected
            or {r["pass"] for r in rows} != expected or not all(p["complete"] for p in passes)):
        raise ValueError("missing, duplicate or incomplete serial pass")
    texts = [Counter(r["text"] for r in rows if r["pass"] == i) for i in sorted(expected)]
    if any(t != texts[0] for t in texts):
        raise ValueError("input differs between passes")
    times = [p["wallSeconds"] for p in passes]
    if any(not math.isfinite(t) or t <= 0 for t in times):
        raise ValueError("invalid wall time")
    wall = sum(times)
    audio, lead, tail, internal, active = (
        sum(r[k] for r in rows) for k in ("duration", "lead", "tail", "internal", "active")
    )
    if not math.isfinite(audio) or audio <= 0 or engine["basis"] != "Serial":
        raise ValueError("expected positive audio duration and Serial basis")
    first, speech = (median(r[k] for r in rows) for k in ("firstMs", "speechMs"))
    return texts, (
        f"{len(rows):3d} {wall:8.2f} {audio:8.2f} {lead:7.2f} {tail:7.2f} "
        f"{internal:7.2f} {active:7.2f} {engine['generationWpm']:7.2f} "
        f"{audio/wall:7.3f} {wall/audio:7.3f} {(audio-lead-tail)/wall:7.3f} "
        f"{first:8.1f} {speech:9.1f}"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("--voice", default="af_heart_original",
                        help="control voice (default: %(default)s). Use af_heart for legacy reports.")
    args = parser.parse_args()
    base = args.voice
    prefix = base + "__experimental_"
    try:
        run = json.loads(args.report.read_text(encoding="utf-8-sig"))
        selected = {}
        packages = set()
        for engine in run["engines"]:
            voice = engine["voice"]
            if voice != base and not voice.startswith(prefix):
                continue
            if voice in selected or voice == prefix:
                raise ValueError("duplicate voice or empty variant")
            packages.add((engine["package"], engine["version"]))
            selected[voice] = summarize(engine, run["rounds"])
        if base not in selected or len(selected) < 2 or len(packages) != 1:
            raise ValueError("need baseline and variants from one engine build")
        if any(texts != selected[base][0] for texts, _ in selected.values()):
            raise ValueError("unmatched input across variants")
        print("Seconds except median first PCM and speech in ms. EdgeX excludes both edges.")
        print("Variant          N     Wall    Audio    Lead    Tail   Inner  Active     WPM   Speed     RTF   EdgeX      PCM    Speech")
        for name in sorted(selected):
            label = "Original" if name == base else name[len(prefix):]
            print(f"{label:15} {selected[name][1]}")
    except (KeyError, TypeError, OSError, ValueError) as exc:
        parser.error(f"Cannot compare this report ({exc})")


if __name__ == "__main__":
    main()
