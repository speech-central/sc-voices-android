// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.energycheck;

/** Wall-clock queue with playable audio added at file completion only. */
final class Scenario {
    static final String PHRASE = "Turn left at the next street.";
    static final String THREE = PHRASE + " " + PHRASE + " " + PHRASE;
    static final String[] CONTROLS = {"Warm-up", "On + ample", "Locked omitted",
        "Expired", "Tight", "Ample", "After LOW omitted", "Three sentences"};
    static final long[] BUDGET = {0, 90000, 0, -1000, 4500, 90000, 0, 9500};
    static final int STREAM = 10;
    static final int BEFORE_LOCK = 2;
    final boolean wakeTest;
    int index, gaps;
    long playableUntil, gapMs;

    Scenario(boolean wakeTest) { this.wakeTest = wakeTest; }
    int count() { return wakeTest ? 4 : CONTROLS.length + STREAM; }
    boolean stream() { return !wakeTest && index >= CONTROLS.length; }
    String label() {
        if (wakeTest && index >= BEFORE_LOCK) return index == 2 ? "Wake across chunks" : "Awake + ample";
        if (stream()) return "Read " + (index - CONTROLS.length + 1);
        return CONTROLS[index];
    }
    String text() { return index == (wakeTest ? 2 : 7) ? THREE : PHRASE; }
    long deadline(long start) {
        if (stream()) {
            if (playableUntil == 0) playableUntil = start + 30_000;
            return playableUntil;
        }
        long budget = wakeTest && index >= BEFORE_LOCK ? 120_000 : BUDGET[index];
        return budget == 0 ? 0 : start + budget;
    }
    void finish(long end, long audioMs) {
        if (stream()) {
            if (end > playableUntil) {
                gaps++;
                gapMs += end - playableUntil;
            }
            playableUntil = Math.max(end, playableUntil) + audioMs;
        }
        index++;
    }
}
