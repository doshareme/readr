# Pocket TTS voice sample credits

## Phonon 31M voice embeddings

The Phonon 31M option downloads English speaker embeddings on demand from [Gradium's Phonon voice catalog](https://huggingface.co/gradium/phonon-voices), which is published under Apache 2.0. Readr currently offers these ten catalog voices: Zoey, Juniper, Everly, Harper, Hadley, Easton, Micah, Trevor, Russell, and Preston. Their embeddings are stored in the app's private files directory and can be removed by clearing Readr's app storage.

Additional reference recordings are downloaded on demand from the pinned Kyutai voice catalog revision `323332d33f997de8394f24a193e1a76df720e01a` and cached in the app's private files directory. They are used as reference audio for Pocket TTS voice conditioning.

- **Alba** — voice performance by Alba MacKenna, `alba-mackenna/casual.wav`, CC BY 4.0.
- **Anna, Vera, George, Jane** — CSTR VCTK recordings `p228_023_enhanced.wav`, `p229_023_enhanced.wav`, `p315_023_enhanced.wav`, and `p339_023_enhanced.wav`, CC BY 4.0. Source: [CSTR Voice Cloning Toolkit](https://huggingface.co/kyutai/tts-voices).
- **Marius, Javert** — Kyutai Unmute voice donation recordings `Selfie.wav` and `Butter.wav`, CC0.
- **Bill Boerst, Caro Davy, Peter Yearsley, Stuart Bell** — Voice-Zero / LibriVox recordings, CC0.

Source catalog and license details: [Kyutai TTS voices](https://huggingface.co/kyutai/tts-voices). License texts: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) and [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/).

These recordings condition synthesized speech; they are not recordings of the generated narration. Do not use a voice to impersonate someone without their explicit, lawful consent or to present generated speech as a genuine recording.
