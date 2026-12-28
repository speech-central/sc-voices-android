// SPDX-License-Identifier: GPL-3.0-or-later
// Integration test: real eSpeak NG 1.52 + the shipped English data and vocabulary.
#include "phonemizer.h"
#include <espeak-ng/speak_lib.h>
#include <algorithm>
#include <cstdlib>
#include <iostream>
#include <string>
#include <vector>

namespace {
using Ids = std::vector<int32_t>;
Ids marks(const Ids& ids) {
    Ids out;
    for (int32_t id : ids) if (id >= 1 && id <= 15) out.push_back(id);
    return out;
}
Ids words(Ids ids) {
    ids.erase(std::remove_if(ids.begin(), ids.end(), [](int32_t id) {
        return id >= 1 && id <= 15;
    }), ids.end());
    return ids;
}
void require(bool condition, const std::string& message) {
    if (!condition) { std::cerr << "FAIL: " << message << '\n'; std::exit(1); }
}
}
int main(int argc, char** argv) {
    if (argc != 4) { std::cerr << "Usage: test DATA_PARENT VOCAB_TSV VOICE\n"; return 2; }
    {
        const char* voice = argv[3];
        nnopt_tts::Phonemizer ph;
        require(ph.init(argv[1], argv[2], voice), "initialize phonemizer");
        const auto* selected = espeak_GetCurrentVoice();
        require(selected && selected->identifier, "selected voice metadata");
        const std::string selected_id = selected->identifier;
        const std::string expected = std::string(voice) == "en-gb" ? "gmw/en" : "gmw/en-US";
        require(selected_id == expected, "expected voice identifier " + expected + ", got " + selected_id);
        std::cout << "Selected " << selected_id << '\n';
        const auto expect = [&](const std::string& text, const Ids& expected) {
            const auto ids = ph.phonemize(text);
            require(!ids.empty() && ids.front() == 0 && ids.back() == 0, "BOS/EOS: " + text);
            require(marks(ids) == expected, "punctuation: " + text);
            return ids;
        };
        const auto statement = expect("You are coming.", {4});
        const auto question = expect("You are coming?", {6});
        const auto exclamation = expect("You are coming!", {5});
        require(words(statement) == words(question) && words(question) == words(exclamation),
                "punctuation must not replace or duplicate words");
        expect("Hello, Alice; wait: really? Yes!", {3, 1, 2, 6, 5});
        expect("She said, \"Are you sure?!\" Then left.", {3, 6, 5, 4});
        expect("She said, “Are you sure?!” Then left.", {3, 6, 5, 4});
        expect("Hello, \"Alice!\"", {3, 5});
        expect("Hello, élan.", {3, 4});
        expect("Hello, 🐇 Alice!", {3, 5});
        expect("Hello, a", {3});
        expect("Hello, a!", {3, 5});
        expect("Hello, I.", {3, 4});
        expect("Wait... Go!", {10, 5});
        expect("Wait… Go!", {10, 5});
        expect("Wait — really?", {9, 6});
        expect("Wait – really?", {9, 6});
        expect("Dr. Smith paid $3.14 at 10:30 a.m. today.", {4});
        expect("Prof. Smith met Mr. Jones?", {6});
        expect("A. Smith works in the U.S. office.", {4});
        expect("This is e.g. a test.", {4});
        expect("1,000 people paid 1.50 each.", {4});
        expect("Don't stop. Well-known words stay intact.", {4, 4});
        expect("This is a test (really).", {4});
        expect("No punctuation", {});
        expect("No punctuation\n", {});
        expect("Hi! Next? End.", {5, 6, 4});
        expect("Will you come?\nYes!", {6, 5});
        expect("Well!   ", {5});
        expect("Well!\xc2\xa0", {5});
        require(ph.phonemize("").empty(), "empty text");
        const auto wait = expect("Wait.", {4});
        expect("Wait?", {6});
        require(ph.phonemize("Wait.") == wait, "no punctuation leaks across requests");
        std::string long_text;
        for (int i = 0; i < 200; ++i) long_text += "ordinary words ";
        expect(long_text + "finished?", {6});
        // Marks: writing a word's own phonemes out must change nothing else.
        const std::string radio = std::string(voice) == "en-gb" ? "ɹˈeɪdɪˌəʊ" : "ɹˈeɪdɪˌoʊ";
        const std::string apple = std::string(voice) == "en-gb" ? "ˈapəl" : "ˈæpəl";
        for (const std::string sentence : {
                "A {} played.", "He went to the {}, and stopped.", "“{}!” said Harry.",
                "Mr. {} is here.", "Was it {}?", "{}", "{} and {}; it was a {}...", "({})",
                "She said {} is over.", "Not {}'s fault.", "{}'d go."}) {
            for (const auto& [word, sounds] : {std::pair<std::string, std::string>{"radio", radio}, {"apple", apple}}) {
                std::string spelled = sentence, marked = sentence;
                for (size_t i; (i = spelled.find("{}")) != std::string::npos;) spelled.replace(i, 2, word);
                for (size_t i; (i = marked.find("{}")) != std::string::npos;)
                    marked.replace(i, 2, "[anything](/" + sounds + "/)");
                require(ph.phonemize(marked, true) == ph.phonemize(spelled), "mark: " + marked);
            }
        }
        // eSpeak respells some words before these, so compare with the word alone.
        for (const std::string ending : {"'ll come.", "'re here.", "'ve gone."}) {
            const auto ids = ph.phonemize("[anything](/" + radio + "/)" + ending, true);
            const auto word = ph.phonemize("radio");
            require(ids.size() > word.size() && std::equal(word.begin(), word.end() - 1, ids.begin()),
                    "mark before " + ending);
        }
        require(ph.phonemize("[x](/ɹˈeɪ_dˈeɪ/)", true) == ph.phonemize("[x](/ɹˈeɪ dˈeɪ/)", true), "joined mark");
        require(ph.phonemize("The [big_radio](/#/) played.", true) == ph.phonemize("The big radio played."),
                "unknown symbols read the word");
        require(ph.phonemize("[radio](/#/) and azoom", true) == ph.phonemize("radio and azoom"), "stand-in in text");
        for (const std::string plain : {"[radio]", "[radio](page)", "[](/a/)", "[radio](//)", "[radio](/a"})
            require(!ph.phonemize(plain, true).empty(), "not a mark: " + plain);
        // Text that sounds like a stand-in, however it is spelled, must not take a
        // mark's phonemes or leave the stand-in to be spoken.
        for (const std::string other : {"azoom", "Azoom", "AZOOM", "Azoome", "Fazoom", "FAZOOM", "Bazooms"}) {
            for (const std::string& sounds : {radio, apple}) {
                const std::string mark = "[music](/" + sounds + "/)";
                require(ph.phonemize(other + " and " + mark + " came.", true) ==
                            ph.phonemize(other + " and music came."), "sounds like a stand-in, before: " + other);
                require(ph.phonemize("The " + mark + " and " + other + " came.", true) ==
                            ph.phonemize("The music and " + other + " came."), "sounds like a stand-in, after: " + other);
            }
            require(ph.phonemize("The [" + other + "](/" + radio + "/) came.", true) ==
                        ph.phonemize("The radio came."), "the marked word itself: " + other);
        }
        require(ph.phonemize("A zoom to the [music](/" + radio + "/) came.", true) ==
                    ph.phonemize("A zoom to the radio came."), "two words are not a stand-in");
        // Off by default: the same reading as if marks did not exist.
        require(ph.phonemize("The [music](/" + radio + "/) came.") !=
                    ph.phonemize("The [music](/" + radio + "/) came.", true), "marks are off by default");
        const auto original = ph.phonemize("After a long walk through the garden.");
        for (const auto* language : {"en-us", "en-gb", "es", "fr", "hi", "it", "pt-BR"}) {
            require(ph.select_voice(language), std::string("switch to ") + language);
            const auto ids = ph.phonemize("Radio.");
            require(ids.size() > 3, std::string("phonemize after switch to ") + language);
        }
        require(ph.select_voice(voice), "return to initial voice");
        require(espeak_GetCurrentVoice() && espeak_GetCurrentVoice()->identifier &&
                expected == espeak_GetCurrentVoice()->identifier, "restore initial language");
        require(original == ph.phonemize("After a long walk through the garden."), "restore initial IDs");
        std::cout << voice << ": punctuation integration checks passed\n";
    }
}
