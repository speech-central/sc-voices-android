// Copyright 2026 Labsii Ltd. SPDX-License-Identifier: Apache-2.0
#include "stream_commands.h"
#include "cl_owned.h"
#include "energy_hint.h"
#include <cassert>
#include <chrono>
#include <iostream>

struct _cl_mem { int value; };
int releases = 0;
extern "C" cl_int CL_API_CALL clReleaseMemObject(cl_mem m) { ++releases; delete m; return CL_SUCCESS; }

static cl_uint selected = EnergyHint::high;
static bool reject = false;
static cl_int CL_API_CALL set_hint(cl_context, cl_uint value) {
    if (reject) return -1;
    selected = value;
    return CL_SUCCESS;
}

static void energy_test() {
    int lookups = 0;
    auto lookup = [&] { ++lookups; return &set_hint; };
    EnergyHint hint;
    assert(hint.begin(nullptr, 0, lookup) && !hint.changed() && lookups == 0);
    assert(hint.begin(nullptr, 2, lookup) && selected == EnergyHint::low);
    assert(hint.restore(nullptr) && selected == EnergyHint::high);
    assert(hint.begin(nullptr, 1, lookup) && selected == EnergyHint::normal);
    reject = true;
    assert(!hint.restore(nullptr));
    assert(!hint.begin(nullptr, 0, lookup)); // refuse to serve HIGH at the wrong level
    reject = false;
    assert(hint.begin(nullptr, 0, lookup) && selected == EnergyHint::high);
    assert(lookups == 1);
    reject = true;
    assert(hint.begin(nullptr, 2, lookup) && !hint.changed() && selected == EnergyHint::high);
    reject = false;
    EnergyHint unsupported;
    assert(unsupported.begin(nullptr, 2, []() -> EnergyHint::Setter { return nullptr; }));
    assert(!unsupported.changed() && unsupported.restore(nullptr));
}

int main() {
    TtsCommand command;
    energy_test();
    assert(tts_parse_say("SAYVE 1 1 1 2 af_heart en-us Test.", command));
    assert(command.energy == 2 && command.voice_id == "af_heart" && command.text == "Test.");
    assert(tts_parse_say("SAYE 2 1 1 1 Fixed.", command));
    assert(command.energy == 1 && command.voice_id.empty() && command.text == "Fixed.");
    assert(tts_parse_say("SAY 3 1 1 @lab4:LOW literal text", command));
    assert(command.energy == 0 && command.text == "@lab4:LOW literal text");
    assert(!command.phoneme_marks);
    assert(tts_parse_say("SAYM 3 1 1 Marked.", command));
    assert(command.phoneme_marks && command.energy == 0 && command.text == "Marked.");
    assert(tts_parse_say("SAYVEM 3 1 1 2 af_heart en-us Marked.", command));
    assert(command.phoneme_marks && command.energy == 2 && command.voice_id == "af_heart" && command.text == "Marked.");
    assert(!tts_parse_say("SAYVE 4 1 1 2 af_heart fr Wrong language.", command));
    for (const char* invalid : {"0", "3", "-1", "LOW", "2.0"})
        assert(!tts_parse_say(std::string("SAYE 5 1 1 ") + invalid + " Hello", command));

    for (const auto* selection : {"af_heart en-us", "bf_alice en-gb", "em_alex es",
                                  "hf_alpha hi", "if_sara it", "pf_dora pt-BR", "ff_siwis fr"}) {
        assert(tts_parse_say(std::string("SAYV 7 3 0.9 ") + selection + " A new voice.", command));
        assert(command.voice_id + " " + command.language == selection);
        assert(command.text == "A new voice." && command.model_rate == 2.f &&
               command.time_ratio == 2.0/3 && command.pitch == 0.9f);
    }
    for (const auto* bad : {"../heart en-us", "af_../heart en-us", "af_a.bin en-us",
                            "af_heart en-gb", "af_heart xx", "bf_alice en-us", "x x", "af_ en-us"})
        assert(!tts_parse_say(std::string("SAYV 2 1 1 ") + bad + " Hello", command));
    assert(!tts_parse_say("SAYV 2 1 1 af_heart en-us", command));
    assert(tts_parse_say("SAYV 2 1 1 af_heart en-us Hello", command));
    assert(tts_parse_say("SAY 1 1.25 0.76 A regular sentence.", command));
    assert(command.voice_id.empty() && command.language.empty());
    assert(command.id == 1 && command.model_rate == 1.25f && command.time_ratio == 1.0 && command.pitch == 0.76f && command.text == "A regular sentence.");
    assert(tts_parse_say("SAY 2 3 1 Fast.", command) && command.model_rate == 2.f && command.time_ratio == 2.0/3);
    assert(tts_parse_say("SAY 3 12 1 Faster.", command) && command.model_rate == 2.f && command.time_ratio == 1.0/3);
    assert(tts_parse_say("SAY 4 0.25 1 Slow.", command) && command.model_rate == 0.5f && command.time_ratio == 1.0);
    assert(!tts_parse_say("SAY -1 1 1 Bad.", command));
    assert(!tts_parse_say("SAY 1 nan 1 Bad.", command));
    assert(!tts_parse_say("SAY 0 1 1 Bad.", command));
    assert(!tts_parse_say("SAY 1 1", command));
    assert(!tts_parse_say("SAY 1 1 1 " + std::string(12001, 'a'), command));
    assert(!tts_parse_say("SAY 1 1 nan Bad.", command));
    assert(!tts_parse_say("SAY 1 1 inf Bad.", command));
    assert(!tts_parse_say("SAY 1 1 Hello.", command));
    for (int pct=50;pct<=160;++pct) {
        assert(tts_parse_say("SAY 1 1 " + std::to_string(pct/100.f) + " Test.", command));
        float base=std::clamp(command.pitch,.76f,1.24f);
        float residual=command.pitch/base;
        assert(residual>=.76f && residual<=1.24f);
        assert((residual==1.f)==(pct>=76 && pct<=124));
        assert(std::abs(base*residual-std::clamp(pct,60,150)/100.f)<1e-5f);
    }
    for (float f : {.98f, .99f, 1.f, 1.01f, 1.02f}) {
        assert(tts_parse_say("SAY 1 1 " + std::to_string(f) + " Hello.", command));
        assert(command.pitch == f);
        assert(nnopt_tts::effective_pitch(command.pitch) == f);
    }
    assert(tts_parse_say("SAY 1 1 1.02 Hello.", command) && command.pitch == 1.02f);
    assert(tts_parse_say("SAY 1 1 1.02001 Hello.", command) && command.pitch > 1.02f);
    assert(tts_parse_say("SAY 1 1 9 Hello.", command) && command.pitch == 1.50f);
    nnopt_tts_cancel(10); // Cancel before dequeue must not be erased by begin.
    nnopt_tts_begin(10);
    assert(nnopt_tts_cancelled());
    nnopt_tts_begin(11);
    nnopt_tts_cancel(10); // Late old cancellation must not stop replacement.
    assert(!nnopt_tts_cancelled());
    nnopt_tts_cancel(11);
    assert(nnopt_tts_cancelled());
    {
        ClOwnedBuffers owned;
        auto first = owned.own(new _cl_mem{1});
        owned.own(new _cl_mem{2});
        owned.release(first);
        owned.release(first); // no double release
    }
    assert(releases == 2);
    try {
        ClOwnedBuffers owned;
        owned.own(new _cl_mem{3});
        owned.own(nullptr);
        assert(false);
    } catch (const std::runtime_error&) {}
    assert(releases == 3);
    int fds[2]; assert(pipe(fds) == 0);
    const auto start = std::chrono::steady_clock::now();
    {
        TtsCommandReader reader(fds[0]);
        const std::string input = "SAY 20 1 1 Hello.\nCANCEL 20\n";
        assert(write(fds[1], input.data(), input.size()) == (ssize_t)input.size());
        assert(reader.next(command) && command.id == 20);
        // Destructor must join even though stdin is still open and idle.
    }
    assert(std::chrono::steady_clock::now() - start < std::chrono::seconds(1));
    close(fds[0]); close(fds[1]);
    std::cout << "Native protocol, cancellation ownership, cleanup and reader-shutdown checks passed\n";
}
