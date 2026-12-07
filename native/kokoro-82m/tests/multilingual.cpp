// SPDX-License-Identifier: GPL-3.0-or-later
#include "phonemizer.h"
#include <espeak-ng/speak_lib.h>
#include <iostream>
int main(int argc, char** argv) {
    if (argc != 6) return 2;
    nnopt_tts::Phonemizer p;
    if (!p.init(argv[1], argv[2], argv[3])) return 1;
    const auto* v = espeak_GetCurrentVoice();
    const auto ids = p.phonemize(argv[5]);
    if (!v || !v->identifier || std::string(v->identifier) != argv[4] || ids.size() < 8) return 1;
    std::cout << v->identifier << ": " << ids.size() << " tokens\n";
}
