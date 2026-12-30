// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: GPL-3.0-or-later
package com.labsii.voices.energycheck;

import com.labsii.voices.system.BufferPolicy;
import com.labsii.voices.system.SystemTtsText;
import com.labsii.voices.runner.EnergyPreference;
import java.util.List;
import java.util.Locale;

/** Desktop check of the actual engine policy against the client's fixed scenario.
 * Times are modeled on the SM-X210, not measurements of this build. */
public final class PolicyReplay {
    public static void main(String[] args) {
        for (boolean wake : new boolean[] {false,true}) {
            Scenario scenario = new Scenario(wake);
            BufferPolicy policy = new BufferPolicy();
            policy.select("heart", null);
            long clock = 200_000;
            int usedLow = 0, recovered = 0;
            while (scenario.index < scenario.count()) {
                int index = scenario.index;
                String label = scenario.label();
                long until = scenario.deadline(clock);
                List<String> chunks = SystemTtsText.INSTANCE.chunks(scenario.text(), Locale.US);
                assert chunks.size() == (scenario.text().equals(Scenario.THREE) ? 3 : 1);
                BufferPolicy.Work work = new BufferPolicy.Work(chunks,1f);
                for (int i=0; i<chunks.size(); i++) {
                    boolean off = index >= 2 && (!wake || (index == 2 && i == 0));
                    BufferPolicy.State state = new BufferPolicy.State(!off,off,off,false,false,false,false);
                    BufferPolicy.Decision d = policy.decide(state, until, clock, work, i, false);
                    boolean low = d.getMode() == EnergyPreference.LOW;
                    if (wake) assert low == off;
                    else if (!scenario.stream()) assert low == (index == 5);
                    if (scenario.stream()) {
                        if (low) usedLow++;
                        else if (usedLow > 0) recovered++;
                    }
                    long gen = low ? 6050 : index == 0 ? 2980 : 2079;
                    System.out.println(label+" "+(i+1)+" "+d.getMode()+" "+d.getReason()+
                        " left="+(until==0?0:until-clock)+" need="+(d.getPredictedMs()+d.getReserveMs()));
                    clock += gen+22;
                    policy.record(work, i, d.getMode(), gen, 2100.0, 30000, !(wake && low), until>0 && clock>=until);
                }
                scenario.finish(clock,2100L*chunks.size());
                clock+=4;
            }
            if (!wake) assert usedLow>0 && recovered>0 && scenario.gaps==0;
        }
        System.out.println("PASS modeled queue, whole-file decisions and wake within a request");
    }
}
