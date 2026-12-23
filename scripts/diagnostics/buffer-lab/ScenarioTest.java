// SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.energycheck;

public final class ScenarioTest {
    public static void main(String[] args) {
        Scenario s = new Scenario(false);
        for (int i = 0; i < Scenario.CONTROLS.length; i++) {
            long d = s.deadline(10000);
            assert d == (Scenario.BUDGET[i] == 0 ? 0 : 10000 + Scenario.BUDGET[i]);
            assert s.text().equals(i == 7 ? Scenario.THREE : Scenario.PHRASE);
            s.finish(12500,2100);
        }
        assert s.stream();
        assert s.deadline(50000) == 80000;
        s.finish(56000,2100);
        assert s.deadline(56100) == 82100;
        s.finish(83000,2100);
        assert s.gaps == 1 && s.gapMs == 900;
        assert s.deadline(83500) == 85100;
        for (int i = 0; i < Scenario.STREAM - 2; i++) s.finish(84000 + i * 2000,2100);
        assert s.index == s.count();
        Scenario w = new Scenario(true);
        w.index = 2;
        assert w.deadline(1000) == 121000 && w.text().equals(Scenario.THREE);
        w.finish(6000,6300);
        assert !w.stream() && w.count() == 4 && w.text().equals(Scenario.PHRASE);
        System.out.println("PASS fixed deadlines, virtual buffer, missed deadline recovery and manual wake plan");
    }
}
