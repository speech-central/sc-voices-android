/*
 * Adreno System TTS integration.
 * SPDX-License-Identifier: GPL-3.0-or-later
 * See NOTICE for upstream copyright and attribution information.
 */
package com.labsii.voices.runner

import java.util.Locale

/** Immutable manifest for voice packs published in the pinned weights revision. */
data class KokoroVoiceSpec(
    val id: String,
    val displayName: String,
    val locale: Locale,
    val phonemizerVoice: String,
    val sha256: String,
) {
    val remotePath: String get() = "voices/$id.bin"
    val localPath: String get() = "assets/voices/$id.bin"
    val voiceName: String get() = id
}

internal object KokoroVoices {
    const val PACK_BYTES = 522_240L

    val all: List<KokoroVoiceSpec> = listOf(
        // Heart remains first and is therefore the default US English voice.
        KokoroVoiceSpec("af_heart", "Heart", Locale.US, "en-us", "d583ccff3cdca2f7fae535cb998ac07e9fcb90f09737b9a41fa2734ec44a8f0b"),
        KokoroVoiceSpec("af_alloy", "Alloy", Locale.US, "en-us", "c4a6b876047fd7fb472edf4ebd63cfac7c3b958a7cae7c106e8f038ca6308c45"),
        KokoroVoiceSpec("af_aoede", "Aoede", Locale.US, "en-us", "4a004c33430762e2461eedb2013fad808ef4ab3121f5300f554476caf58d8361"),
        KokoroVoiceSpec("af_bella", "Bella", Locale.US, "en-us", "f69d836209b78eb8c66e75e3cda491e26ea838a3674257e9d4e5703cbaf55c8b"),
        KokoroVoiceSpec("af_jessica", "Jessica", Locale.US, "en-us", "a240a5e3c15b43563d6e923bdca8ef5613a23471d9b77653694012435df23bd8"),
        KokoroVoiceSpec("af_kore", "Kore", Locale.US, "en-us", "9be5221b6a941c04b561959b8ff0b06e809444dcc4ab7e75a7b23606f691819e"),
        KokoroVoiceSpec("af_nicole", "Nicole", Locale.US, "en-us", "cd2191ab31b914ed7b318416b0e4440fdf392ddad9106a060819aa600a64f59a"),
        KokoroVoiceSpec("af_nova", "Nova", Locale.US, "en-us", "18778272caa0d0eebaea251c35fd635f038434f9eee5e691d02a174bd328414f"),
        KokoroVoiceSpec("af_river", "River", Locale.US, "en-us", "00a2bcf82b1d86e8f19902ede58c65ccf6c0e43b44b7d74fad54e5d8933c9c30"),
        KokoroVoiceSpec("af_sarah", "Sarah", Locale.US, "en-us", "4409fbc125afabacc615d94db5398d847006a737b0247d6892b7a9a0007a2f0a"),
        KokoroVoiceSpec("af_sky", "Sky", Locale.US, "en-us", "4435255c9744f3f31659e0d714ab7689bf65d9e77ec1cce060f083912614f0b9"),
        KokoroVoiceSpec("am_adam", "Adam", Locale.US, "en-us", "162b035ed91cfc48b6046982184c645f72edcdd1b82843347f605d7bf7b15716"),
        KokoroVoiceSpec("am_echo", "Echo", Locale.US, "en-us", "3968b92c3c4cd1c4416dbded36c13eaa388a90d5788d02a13e4d781f5f8cf3c3"),
        KokoroVoiceSpec("am_eric", "Eric", Locale.US, "en-us", "e8b5be17edd1e3636901ce7598baafe2dc8dd8ff707a0c23bf9e461add7e2832"),
        KokoroVoiceSpec("am_fenrir", "Fenrir", Locale.US, "en-us", "c27989f741f7ee34d273a39d8a595cc0837d35f5ced9a29b7cc162614616df43"),
        KokoroVoiceSpec("am_liam", "Liam", Locale.US, "en-us", "52403be32fd047c6a44517cb0bcd6b134f2a18baa73e70ef41651e0eab921ade"),
        KokoroVoiceSpec("am_michael", "Michael", Locale.US, "en-us", "1d1f21dd8da39c30705cd4c75d039d265e9bc4a2a93ed09bc9e1b1225eb95ba1"),
        KokoroVoiceSpec("am_onyx", "Onyx", Locale.US, "en-us", "da5d135b424164916d75a68ffb4c2abce3d7d5ccc82dd1ee6cf447ce286145e6"),
        KokoroVoiceSpec("am_puck", "Puck", Locale.US, "en-us", "fcf73c989033e9233e0b98713eca600c8c74dcc1614b37009d5450ff4a2274a0"),
        KokoroVoiceSpec("am_santa", "Santa", Locale.US, "en-us", "61150cf726ab6c5ed7a99f90a304f91f5a72c00c592e89ec94e5df11c319227a"),
        KokoroVoiceSpec("bf_alice", "Alice", Locale.UK, "en-gb", "08afa6ba24da61ea5e8efa139e5aadc938d83f0a6da5a900adaf763ac1da5573"),
        KokoroVoiceSpec("bf_emma", "Emma", Locale.UK, "en-gb", "669fe0647f9dd04fcab92f1439a40eeb4c8b4ab1f82e4996fe3d918ce4a63b73"),
        KokoroVoiceSpec("bf_isabella", "Isabella", Locale.UK, "en-gb", "3754352c4aaa46d17f27654ab7518d65b62ad6163a0f55a5f4330c2da2c4e94f"),
        KokoroVoiceSpec("bf_lily", "Lily", Locale.UK, "en-gb", "5e0ee32ebe64a467124976b14e69590746f1c4ce41a12b587a50c862edfea335"),
        KokoroVoiceSpec("bm_daniel", "Daniel", Locale.UK, "en-gb", "6b3194bbceffb746733cbc22c8f593dd44e401a71d53895a2dca891bc595a1e8"),
        KokoroVoiceSpec("bm_fable", "Fable", Locale.UK, "en-gb", "f889083196807b4adb15e9204252165f503b8d33d3982e681c52443c49d798f1"),
        KokoroVoiceSpec("bm_george", "George", Locale.UK, "en-gb", "c4b235a4c1f2cd3b939fed08b899ce9385638b763f7b73a59616c4fc9bd6c9bc"),
        KokoroVoiceSpec("bm_lewis", "Lewis", Locale.UK, "en-gb", "b8f671cef828c30e66fdf0b0756a76bba58f6bb3398cbbf27058642acbcedb97"),
        KokoroVoiceSpec("ef_dora", "Dora", Locale.forLanguageTag("es-ES"), "es", "f66ec66bd295acb18372e37008533a9a3228483ccd294e7538d5d9294ac9a532"),
        KokoroVoiceSpec("em_alex", "Alex", Locale.forLanguageTag("es-ES"), "es", "27809e9eafdcbcfff90a3016c697568676531de2a2c39cee29c96c7bd6b83e95"),
        KokoroVoiceSpec("em_santa", "Santa", Locale.forLanguageTag("es-ES"), "es", "ad43b774e1ca24d05c6161297d8aeb770ac3d29bb95daf516727af5f7d543683"),
        KokoroVoiceSpec("hf_alpha", "Alpha", Locale.forLanguageTag("hi-IN"), "hi", "040be6a4425411cc01fda5fd06693c76bfa78572632852bc8cda9c99232ffb56"),
        KokoroVoiceSpec("hf_beta", "Beta", Locale.forLanguageTag("hi-IN"), "hi", "cd83ae0bb9b2e4e4fb92b4973bd8d1822ca0036d3c498bf4fc89aa8e33917cc7"),
        KokoroVoiceSpec("hm_omega", "Omega", Locale.forLanguageTag("hi-IN"), "hi", "b02d9222d9ed00ce26b302173a862c2c93f96cc40b5c422b8d14910b9ff34137"),
        KokoroVoiceSpec("hm_psi", "Psi", Locale.forLanguageTag("hi-IN"), "hi", "644daf88ba8aeb7bd08950bbdcd4453bb280864e49dc4df93fabc6be32e03f37"),
        KokoroVoiceSpec("if_sara", "Sara", Locale.forLanguageTag("it-IT"), "it", "409b69248798fcdc2542330c76953d230710f19b057e59cb82fdc3c4cf71265c"),
        KokoroVoiceSpec("im_nicola", "Nicola", Locale.forLanguageTag("it-IT"), "it", "bc578e510d52a96d6940d46f12e96d7b3df00905dbea075113226d100e6e1ab0"),
        KokoroVoiceSpec("pf_dora", "Dora", Locale.forLanguageTag("pt-BR"), "pt-BR", "3da7b5b2d91847ebf5646f57631af6ececae3c29a89cd300f06edf9aa6cfe9ee"),
        KokoroVoiceSpec("pm_alex", "Alex", Locale.forLanguageTag("pt-BR"), "pt-BR", "0175c753f59c54e7fd5a995bedef0c5ff2fb67e0043dd3dcb2ae74ec2acbeb2a"),
        KokoroVoiceSpec("pm_santa", "Santa", Locale.forLanguageTag("pt-BR"), "pt-BR", "8b012db3185778afe2e45a62cbad69db73021774fe68dda634bcc748a982eede"),
        KokoroVoiceSpec("ff_siwis", "Siwis", Locale.FRANCE, "fr", "a35f5675ad08948e326ae75fd0ea16ba5d0042e4f76b5f3d1df77d0a48c54861"),
    )
}

// Speech samples follow the requested voice language, independently of the UI locale.
internal fun sampleResFor(locale: Locale): Int = when (locale.language) {
    "fr" -> com.labsii.voices.R.string.voice_sample_fr
    "es" -> com.labsii.voices.R.string.voice_sample_es
    "hi" -> com.labsii.voices.R.string.voice_sample_hi
    "it" -> com.labsii.voices.R.string.voice_sample_it
    "pt" -> com.labsii.voices.R.string.voice_sample_pt
    else -> com.labsii.voices.R.string.voice_sample_en
}
