// On-device G2P phonemizer + chunker. See phonemizer.h. NO Python, NO network.

#include "phonemizer.h"
#include "startup_diagnostics.h"

// Compiled only when espeak-ng is vendored + linked (CMake defines
// NNOPT_TTS_STREAMING). Without it this TU is empty so the existing build is
// unaffected until espeak is vendored.
#ifdef NNOPT_TTS_STREAMING

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <set>
#include <sstream>

#include <espeak-ng/speak_lib.h>

namespace nnopt_tts {

// ---------------------------------------------------------------------------
// chunk_text — faithful port of the retired stream.py chunk_text().
// ---------------------------------------------------------------------------

namespace {

std::vector<std::string> split_ws(const std::string& s) {
    std::vector<std::string> out;
    std::istringstream iss(s);
    std::string w;
    while (iss >> w) out.push_back(w);
    return out;
}

std::string join_ws(const std::vector<std::string>& v, size_t from, size_t to) {
    std::string out;
    for (size_t i = from; i < to && i < v.size(); ++i) {
        if (!out.empty()) out += ' ';
        out += v[i];
    }
    return out;
}

bool ends_with_any(const std::string& s, const char* chars) {
    if (s.empty()) return false;
    return std::strchr(chars, s.back()) != nullptr;
}

size_t word_count(const std::string& s) { return split_ws(s).size(); }

// Equivalent of re.split(r'(?<=[.!?;:,])\s+', rest): cut on a whitespace run
// whose immediately-preceding non-space char is clause punctuation.
std::vector<std::string> split_on_clause_punct(const std::string& rest) {
    std::vector<std::string> parts;
    std::string cur;
    for (size_t i = 0; i < rest.size(); ++i) {
        char c = rest[i];
        if (std::isspace((unsigned char)c)) {
            char prev = cur.empty() ? '\0' : cur.back();
            if (prev && std::strchr(".!?;:,", prev)) {
                while (i + 1 < rest.size() && std::isspace((unsigned char)rest[i + 1])) ++i;
                parts.push_back(cur);
                cur.clear();
                continue;
            }
        }
        cur += c;
    }
    if (!cur.empty()) parts.push_back(cur);
    return parts;
}

}  // namespace

std::vector<std::string> chunk_text(const std::string& text,
                                    int first_max_words, int max_words) {
    std::vector<std::string> words = split_ws(text);
    if (words.empty()) return {};

    size_t first_n = words.size();
    bool broke = false;
    for (size_t i = 0; i < (size_t)first_max_words && i < words.size(); ++i) {
        if (ends_with_any(words[i], ",.!?;:")) { first_n = i + 1; broke = true; break; }
    }
    if (!broke) first_n = std::min((size_t)first_max_words, words.size());

    std::vector<std::string> chunks;
    chunks.push_back(join_ws(words, 0, first_n));
    std::string rest = join_ws(words, first_n, words.size());
    if (rest.empty()) return chunks;

    std::vector<std::string> parts;
    for (std::string& p : split_on_clause_punct(rest)) {
        size_t b = p.find_first_not_of(" \t");
        size_t e = p.find_last_not_of(" \t");
        if (b == std::string::npos) continue;
        p = p.substr(b, e - b + 1);
        std::vector<std::string> pw = split_ws(p);
        if ((int)pw.size() > max_words) {
            int n_pieces = ((int)pw.size() + max_words - 1) / max_words;   // ceil
            int per = ((int)pw.size() + n_pieces - 1) / n_pieces;          // balanced
            for (size_t i = 0; i < pw.size(); i += per)
                parts.push_back(join_ws(pw, i, i + per));
        } else {
            parts.push_back(p);
        }
    }

    std::string cur;
    for (const std::string& p : parts) {
        int cap = std::min(max_words, 4 + 4 * (int)chunks.size());
        std::string cand = cur.empty() ? p : cur + " " + p;
        if (!cur.empty() && (int)word_count(cand) > cap) {
            chunks.push_back(cur);
            cur = p;
        } else {
            cur = cand;
        }
        if (ends_with_any(cur, ".!?") && (int)word_count(cur) >= 4) {
            chunks.push_back(cur);
            cur.clear();
        }
    }
    if (!cur.empty()) chunks.push_back(cur);
    return chunks;
}

// ---------------------------------------------------------------------------
// Phonemizer
// ---------------------------------------------------------------------------

namespace {

int utf8_len(unsigned char lead) {
    if (lead < 0x80) return 1;
    if ((lead >> 5) == 0x06) return 2;
    if ((lead >> 4) == 0x0E) return 3;
    if ((lead >> 3) == 0x1E) return 4;
    return 1;
}

size_t previous_codepoint(const std::string& text, size_t end) {
    if (end == 0) return 0;
    --end;
    while (end > 0 && (static_cast<unsigned char>(text[end]) & 0xc0) == 0x80) --end;
    return end;
}

bool closing_mark_or_space(const std::string& value) {
    return (value.size() == 1 &&
            (std::isspace(static_cast<unsigned char>(value[0])) ||
             std::strchr("\"')]}>", value[0]) != nullptr)) ||
           value == "”" || value == "’" || value == "»" ||
           value == "\xc2\xa0" || value == "\xe2\x80\xaf";
}

bool abbreviation_period(const std::string& text, size_t dot, size_t next) {
    // A final abbreviation may also end a sentence. Suppress its dot only
    // when another word follows. Decimal points never end an eSpeak clause.
    while (next < text.size()) {
        const size_t end = std::min(text.size(), next + utf8_len(text[next]));
        if (!closing_mark_or_space(text.substr(next, end - next))) break;
        next = end;
    }
    if (next >= text.size()) return false;
    size_t begin = dot;
    while (begin > 0) {
        const unsigned char c = text[begin - 1];
        if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '.')) break;
        --begin;
    }
    std::string word = text.substr(begin, dot - begin);
    for (char& c : word) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    static const std::set<std::string> abbreviations = {
        "mr", "mrs", "ms", "dr", "prof", "rev", "hon", "sr", "jr", "st",
        "vs", "etc", "e.g", "i.e", "fig", "no", "inc", "ltd", "dept",
        "approx", "a.m", "p.m",
    };
    if (abbreviations.count(word)) return true;
    // Initials and dotted initialisms, e.g. A. Smith and U.S. policy.
    if (word.size() == 1) return true;
    if (word.size() >= 3 && word.size() % 2 == 1) {
        bool initials = true;
        for (size_t i = 0; i < word.size(); ++i) {
            if ((i % 2 == 1 && word[i] != '.') ||
                (i % 2 == 0 && !(word[i] >= 'a' && word[i] <= 'z'))) initials = false;
        }
        if (initials) return true;
    }
    return false;
}

std::string clause_punctuation(const std::string& text, size_t consumed_begin,
                               const void* next_clause) {
    size_t end = next_clause ? static_cast<const char*>(next_clause) - text.c_str() : text.size();
    // eSpeak NG 1.52 reads one UTF-8 codepoint ahead and retains it internally.
    // Its returned pointer is AFTER that character, not at the clause boundary.
    // Leave that lookahead out; never feed the consumed text back to eSpeak.
    if (next_clause && end > consumed_begin) end = previous_codepoint(text, end);
    while (end > consumed_begin) {
        const size_t begin = previous_codepoint(text, end);
        if (!closing_mark_or_space(text.substr(begin, end - begin))) break;
        end = begin;
    }
    const size_t punctuation_end = end;
    while (end > consumed_begin) {
        const size_t begin = previous_codepoint(text, end);
        const std::string mark = text.substr(begin, end - begin);
        if (!(mark.size() == 1 && std::strchr(";:,.!?", mark[0])) &&
            mark != "—" && mark != "–" && mark != "…") break;
        end = begin;
    }
    std::string punctuation = text.substr(end, punctuation_end - end);
    if (punctuation == "." && abbreviation_period(text, end, punctuation_end)) return {};
    if (punctuation.size() >= 3 && punctuation.find_first_not_of('.') == std::string::npos) return "…";
    if (punctuation == "–") return "—";
    return punctuation;
}

// Text -> IPA in the current eSpeak voice, with clause punctuation restored.
std::string text_to_ipa(const std::string& text) {
    // phonememode bit 1 (0x02) = IPA UTF-8 output; espeak still emits a space at
    // word boundaries (matched against the vocab space token, id 16).
    std::string phonemes;
    const char* text_c = text.c_str();
    const void* inptr = static_cast<const void*>(text_c);
    while (inptr != nullptr) {
        const size_t consumed_begin = static_cast<const char*>(inptr) - text_c;
        const char* clause =
            espeak_TextToPhonemes(&inptr, espeakCHARS_UTF8, /*phonememode=*/0x02);
        if (clause && *clause) {
            if (!phonemes.empty()) phonemes += ' ';
            phonemes += clause;
            // The IPA API omits punctuation. Restore the actual clause ending
            // for Kokoro's learned prosody, without splitting synthesis further.
            phonemes += clause_punctuation(text, consumed_begin, inptr);
        }
    }
    return phonemes;
}

// ---------------------------------------------------------------------------
// Phoneme marks: [word](/phonemes/), the notation of Kokoro's own G2P (misaki).
//
// eSpeak reads the whole sentence with a stand-in word where each mark is, and
// the stand-in's phonemes are then replaced by the given ones. Phonemizing the
// text on either side separately would change it: a lone "a" becomes the letter
// name, "to" its strong form, and clause punctuation is lost.
// ---------------------------------------------------------------------------

struct PhonemeMark {
    size_t begin = 0, end = 0;   // byte range of the whole mark
    std::string word, phonemes;
};

bool next_mark(const std::string& text, size_t from, PhonemeMark& out) {
    for (size_t open = text.find('[', from); open != std::string::npos;
         open = text.find('[', open + 1)) {
        const size_t close = text.find_first_of("[]", open + 1);
        if (close == std::string::npos) return false;
        if (close == open + 1 || text.compare(close, 3, "](/") != 0) continue;
        const size_t slash = text.find('/', close + 3);
        if (slash == std::string::npos) return false;
        if (slash == close + 3 || text.compare(slash, 2, "/)") != 0) continue;
        out.begin = open;
        out.end = slash + 2;
        out.word = text.substr(open + 1, close - open - 1);
        out.phonemes = text.substr(close + 3, slash - close - 3);
        // The app joins a mark's words with '_' so no text splitter can cut it.
        std::replace(out.word.begin(), out.word.end(), '_', ' ');
        std::replace(out.phonemes.begin(), out.phonemes.end(), '_', ' ');
        return true;
    }
    return false;
}

// Length of the stress mark (U+02C8, U+02CC) at i, or 0.
size_t stress_len(const std::string& s, size_t i) {
    return s.compare(i, 2, "\xcb\x88") == 0 || s.compare(i, 2, "\xcb\x8c") == 0 ? 2 : 0;
}

// End of key in ipa if it starts at i, ignoring stress (which depends on the
// sentence), or npos.
size_t match_end(const std::string& ipa, size_t i, const std::string& key) {
    size_t k = 0;
    while (true) {
        while (k < key.size() && stress_len(key, k)) k += stress_len(key, k);
        if (k == key.size()) return i;
        while (i < ipa.size() && stress_len(ipa, i)) i += stress_len(ipa, i);
        if (i >= ipa.size() || ipa[i++] != key[k++]) return std::string::npos;
    }
}

bool starts_with_vowel(const std::string& phonemes) {
    size_t i = 0;
    while (i < phonemes.size() && stress_len(phonemes, i)) i += stress_len(phonemes, i);
    if (i >= phonemes.size()) return false;
    static const std::set<std::string> vowels = {
        "a", "e", "i", "o", "u", "y", "æ", "ɐ", "ɑ", "ɒ", "ɔ", "ə", "ɚ", "ɛ", "ɜ",
        "ɝ", "ɞ", "ɘ", "ɤ", "ɨ", "ɪ", "ɯ", "ɵ", "ʉ", "ʊ", "ʌ", "ʏ", "ø", "œ", "ɶ",
        "ᵻ",
        "A", "I", "O", "Q", "W", "Y", "ᵊ",  // Kokoro's own diphthong symbols
    };
    return vowels.count(phonemes.substr(i, utf8_len(phonemes[i]))) != 0;
}

}  // namespace

Phonemizer::~Phonemizer() {
    if (ready_) espeak_Terminate();
}

bool Phonemizer::select_voice(const std::string& voice) {
    // The downloaded British voice is named "en". "en-gb" is its language
    // tag, which eSpeak NG 1.52's name-based lookup does not resolve.
    const char* espeak_voice = voice == "en-gb" ? "en" : voice.c_str();
    startup_marker("espeak_voice_begin", espeak_voice);
    if (espeak_SetVoiceByName(espeak_voice) != EE_OK) {
        std::fprintf(stderr, "FATAL Phonemizer: espeak voice '%s' not found.\n",
                     voice.c_str());
        return false;
    }

    const auto* selected = espeak_GetCurrentVoice();
    startup_marker("espeak_voice_end", selected && selected->identifier ? selected->identifier : "unknown");
    return true;
}

bool Phonemizer::init(const std::string& espeak_data_parent,
                      const std::string& vocab_tsv,
                      const std::string& voice) {
    startup_marker("espeak_init_begin");
    int sr = espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, /*buflength=*/0,
                               espeak_data_parent.c_str(), /*options=*/0);
    startup_marker("espeak_init_end");
    if (sr < 0) {
        std::fprintf(stderr,
                     "FATAL Phonemizer: espeak_Initialize failed (path=%s). Is "
                     "espeak-ng-data present on device?\n",
                     espeak_data_parent.c_str());
        return false;
    }
    if (!select_voice(voice)) {
        espeak_Terminate();
        return false;
    }
    startup_marker("vocab_begin");
    std::ifstream in(vocab_tsv);
    if (!in) {
        std::fprintf(stderr, "FATAL Phonemizer: cannot open vocab tsv %s\n",
                     vocab_tsv.c_str());
        espeak_Terminate();
        return false;
    }
    std::string line;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty()) continue;
        size_t tab = line.find('\t');
        if (tab == std::string::npos) continue;
        std::string ph = line.substr(0, tab);
        int32_t id = (int32_t)std::strtol(line.c_str() + tab + 1, nullptr, 10);
        if (ph.empty()) { pad_id_ = id; continue; }
        vocab_.emplace_back(ph, id);
    }
    if (vocab_.empty()) {
        std::fprintf(stderr, "FATAL Phonemizer: vocab tsv %s yielded 0 entries\n",
                     vocab_tsv.c_str());
        espeak_Terminate();
        return false;
    }
    std::sort(vocab_.begin(), vocab_.end(),
              [](const auto& a, const auto& b) { return a.first.size() > b.first.size(); });

    startup_marker("vocab_end");
    ready_ = true;
    std::fprintf(stderr, "Phonemizer ready: espeak sr=%d, %zu phonemes, voice=%s\n",
                 sr, vocab_.size(), voice.c_str());
    return true;
}

bool Phonemizer::known(const std::string& phonemes) const {
    for (size_t i = 0; i < phonemes.size();) {
        const std::string symbol = phonemes.substr(i, utf8_len(phonemes[i]));
        if (std::none_of(vocab_.begin(), vocab_.end(),
                         [&](const auto& kv) { return kv.first == symbol; })) return false;
        i += symbol.size();
    }
    return phonemes.find_first_not_of(' ') != std::string::npos;
}

std::string Phonemizer::to_phonemes(const std::string& text) const {
    PhonemeMark mark;
    if (!next_mark(text, 0, mark)) return text_to_ipa(text);

    // Invented words, unlikely in ordinary text. Which one depends on
    // the first given sound, because it changes the word before ("the", "a").
    // They end in a consonant, as British English adds a linking r after "-a",
    // and keep their sounds before 's, 'll, 'd, 're and 've.
    static const std::string kVowelWord = "azoom", kConsonantWord = "fazoom";
    std::string marked, plain;   // plain: every mark reduced to its word
    std::vector<PhonemeMark> used;
    size_t at = 0;
    do {
        const std::string before = text.substr(at, mark.begin - at);
        marked += before;
        plain += before + mark.word;
        if (known(mark.phonemes)) {
            marked += starts_with_vowel(mark.phonemes) ? kVowelWord : kConsonantWord;
            used.push_back(mark);
        } else {
            marked += mark.word;   // not phonemes Kokoro has: read the word
        }
        at = mark.end;
    } while (next_mark(text, at, mark));
    marked += text.substr(at);
    plain += text.substr(at);
    if (used.empty()) return text_to_ipa(plain);

    const std::string vowel_key = text_to_ipa(kVowelWord);
    const std::string consonant_key = text_to_ipa(kConsonantWord);
    const std::string ipa = text_to_ipa(marked);
    std::string out;
    size_t next = 0;
    for (size_t i = 0; i < ipa.size();) {
        // The longer key first: it ends in the shorter one.
        size_t end = match_end(ipa, i, consonant_key);
        const bool vowel = end == std::string::npos;
        if (vowel) end = match_end(ipa, i, vowel_key);
        if (end == std::string::npos) {
            out += ipa[i++];
            continue;
        }
        // Something else in the text sounds like a stand-in, whatever its spelling,
        // so which match is the mark is a guess. Read the words instead.
        if (next == used.size() || vowel != starts_with_vowel(used[next].phonemes))
            return text_to_ipa(plain);
        out += used[next++].phonemes;
        i = end;
    }
    // A stand-in eSpeak changed or merged: read the words rather than lose any.
    return next == used.size() ? out : text_to_ipa(plain);
}

std::vector<int32_t> Phonemizer::phonemize(const std::string& text, bool phoneme_marks) const {
    std::vector<int32_t> ids;
    if (!ready_ || text.empty()) return ids;

    const std::string phonemes = phoneme_marks ? to_phonemes(text) : text_to_ipa(text);

    static std::set<std::string> warned;
    ids.push_back(pad_id_);
    size_t i = 0;
    while (i < phonemes.size()) {
        bool matched = false;
        for (const auto& kv : vocab_) {  // sorted longest-first → longest match
            const std::string& key = kv.first;
            if (key.size() <= phonemes.size() - i &&
                std::memcmp(phonemes.data() + i, key.data(), key.size()) == 0) {
                ids.push_back(kv.second);
                i += key.size();
                matched = true;
                break;
            }
        }
        if (!matched) {
            int adv = utf8_len((unsigned char)phonemes[i]);
            if (std::getenv("NNOPT_DEBUG_LAYERS")) {
                std::string sym = phonemes.substr(i, adv);
                if (warned.insert(sym).second)
                    std::fprintf(stderr, "Phonemizer: skipping unknown phoneme '%s'\n",
                                 sym.c_str());
            }
            i += adv;
        }
    }
    ids.push_back(pad_id_);
    return ids;
}

}  // namespace nnopt_tts

#endif  // NNOPT_TTS_STREAMING
