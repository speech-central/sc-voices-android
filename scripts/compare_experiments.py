#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare matched TTSBenchmark Versions serial runs without printing corpus text."""
import argparse
from collections import Counter, defaultdict
import json
import math
from pathlib import Path
from statistics import mean, median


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
    # Match repeated sentences by occurrence within each pass.
    durations = defaultdict(list)
    for row in rows:
        duration = row["duration"]
        if not math.isfinite(duration) or duration <= 0:
            raise ValueError("invalid request duration")
        durations[row["pass"], row["text"]].append(duration)
    return texts, durations, passes, (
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
    parser.add_argument("--reference", metavar="LABEL",
                        help="compare against a variant label, e.g. norm, instead of the original")
    args = parser.parse_args()
    base = args.voice
    prefix = base + "__experimental_"
    reference = prefix + args.reference if args.reference else base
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
        if reference not in selected or len(selected) < 2 or len(packages) != 1:
            raise ValueError("need the reference and a comparator from one build. For variant-only runs use --reference LABEL")
        if any(result[0] != selected[reference][0] for result in selected.values()):
            raise ValueError("unmatched input across variants")
        print("Seconds except median first PCM and speech in ms. EdgeX excludes both edges.")
        print("Variant          N     Wall    Audio    Lead    Tail   Inner  Active     WPM   Speed     RTF   EdgeX      PCM    Speech")
        labels = {name: "Original" if name == base else name[len(prefix):] for name in selected}
        for name in sorted(selected):
            print(f"{labels[name]:15} {selected[name][3]}")
        _, control, baseline, _ = selected[reference]
        print(f"Matched requests vs {labels[reference]} (positive throughput means faster)")
        for name, (_, durations, passes, _) in selected.items():
            if name == reference:
                continue
            delta = [1000 * abs(x - y) for key in control
                     for x, y in zip(durations[key], control[key])]
            gain = sum(p["wallSeconds"] for p in baseline) / sum(p["wallSeconds"] for p in passes) - 1
            print(f"{labels[name]} throughput {gain:+.2%}, absolute duration change "
                  f"mean {mean(delta):.1f} ms, max {max(delta):.1f} ms")
        print("Serial passes in run order (wall seconds)")
        for number in range(1, run["rounds"] + 1):
            entries = [(name, p) for name, (_, _, passes, _) in selected.items()
                       for p in passes if p["pass"] == number]
            for name, entry in sorted(entries, key=lambda item: item[1].get("position", 0)):
                print(f"Pass {number} position {entry.get('position', '?')} "
                      f"{labels[name]} {entry['wallSeconds']:.4f} s, thermal {entry.get('thermal', '?')}")
    except (KeyError, TypeError, OSError, ValueError) as exc:
        parser.error(f"Cannot compare this report ({exc})")


if __name__ == "__main__":
    main()
