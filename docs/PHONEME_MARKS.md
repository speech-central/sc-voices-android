# Phoneme marks

A reading app can give the exact sound of a word that eSpeak NG gets wrong:

    He cast a [Patronus](/pətɹˈoʊnəs/).

The notation is the one Kokoro's own Python front end (misaki) uses. The marked
word is spoken from the phonemes between the slashes. The rest of the sentence
goes through eSpeak NG as before, and text without a mark is not affected.

- Phonemes are IPA as eSpeak NG writes it, limited to the symbols in
  `native/kokoro-82m/assets/phoneme_vocab.tsv`. Note `ɡ` (U+0261), not `g`.
- If any symbol is not in that table, the word in the square brackets is read
  the usual way. Nothing is dropped silently.
- A mark may hold several words, in the brackets and in the phonemes. A `_` is
  the same as a space.
- Put a possessive or plural ending inside the mark:
  `[Patronus's](/pətɹˈoʊnəsᵻz/)`.
- Keep a mark under 160 characters. The text splitter may cut a longer one.
- British and American voices need different phonemes. The app sending the text
  knows which voice it chose.

A relative Markdown link such as `[home](/about/)` has the same form. An app
should remove Markdown before sending text to any TTS engine.

`scripts/test_phonemizer_punctuation.sh` covers the native part, and
`SystemTtsTextTest` covers splitting long text.
