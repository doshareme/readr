# Readr

Readr is an Android document reader that turns PDFs and other document formats into narrated, resumable reading sessions. It combines document extraction, live highlighting, local or cloud text-to-speech, AI summaries, and optional Story Mode ambience.

## Features

- Open PDF, EPUB, Word, text, HTML, XML, and comic archive documents from Android storage.
- Resume documents from saved reading progress.
- Double-tap a word or paragraph area to start narration near that point.
- On-device TTS support with voice, language, and speed controls.
- Rumik cloud TTS support with configurable voice profile:
  - gender
  - age range
  - regional accent
- Queued cloud narration that requests the next chunk before the current audio finishes.
- Cloud websocket retry for transient audio stream failures.
- Research Paper Mode for wide or multi-column technical PDFs.
- Story Mode, which searches Freesound for cue words in the current text and plays a 10-second background preview at 60% volume with fade-out.
- On-device document summaries with ML Kit GenAI Summarization (Gemini Nano via AICore, supported phones only), with summary playback.

## Project Structure

```text
Readr/
├── app/          Main Android app, Compose UI, navigation, onboarding, summaries
├── core-domain/  Shared domain models, repository interfaces, playback state
├── core-data/    Room database and persistence repositories
├── core-ui/      Shared Compose theme and UI primitives
├── pdf/          Document opening, PDF rendering, text/layout extraction
├── playback/     Narration playback controller and utterance chunking
├── storage/      Android storage/document descriptor integration
└── tts/          Android TTS, Rumik cloud TTS, Freesound Story Mode support
```

## Requirements

- Android Studio
- JDK 17
- Android SDK with compile SDK 36
- Gradle wrapper included in the repository

Minimum Android SDK: 26.

## Ask (on-device Q&A)

Ask answers questions about the visible page with [Qwen3.5-4B](https://huggingface.co/litert-community/Qwen3.5-4B)
(Apache-2.0, `Qwen3.5-4B_mixed_int4.litertlm`, 2.75 GB) on the phone's CPU through
[LiteRT-LM](https://ai.google.dev/edge/litert-lm/android). It is offered on 64-bit phones with about 8 GB of memory.
The model is larger than Play's 1.5 GB per-asset-pack limit, so it ships split across two on-demand packs
(`ask_model_part1_pack`, `ask_model_part2_pack`) that the app joins and checks (SHA-256) after download.

## Voice models (Play asset packs)

Pocket-TTS and Phonon models ship as on-demand Play asset packs (`pocket_tts_pack`, `phonon_tts_pack`).
Play downloads a pack the first time its voice is selected. Builds not installed from Play
(Android Studio runs, sideloads) download the same pinned files directly instead.

Generate the pack files before building a release bundle (the build fails without them).
The script needs about 6 GB free while it runs:

```bash
./scripts/build-model-packs.sh
./gradlew :app:bundleRelease
```

## Feature flags and API keys

Cloud voice (Rumik) and Story Mode are hidden in release builds. To turn them back on, set
`readr.cloudVoice=true` / `readr.storyMode=true` in `gradle.properties` and provide keys in
`local.properties`, `.env`, or environment variables:

```properties
RUMIK_API_KEY=your_rumik_key        # or SILK_API_KEY
FREESOUND_API_TOKEN=your_freesound_token
```

Keys are only compiled in while their feature is enabled. Summaries run on device and need no key.

## Build

Compile the debug Kotlin sources:

```bash
./gradlew :app:compileDebugKotlin
```

Build the debug APK:

```bash
./gradlew :app:assembleDebug
```

Run unit tests:

```bash
./gradlew testDebugUnitTest
```

Run Android lint:

```bash
./gradlew lintDebug
```

## Cloud TTS

Cloud narration uses Rumik over websocket. Readr sends paragraph-sized chunks and queues the next chunk shortly before the current audio ends to reduce gaps. If the websocket fails before audio completes, the app retries with a fresh websocket session for the same text.

Voice descriptions are generated from onboarding preferences:

```text
a <gender> voice in <age> with <region> accent and casual speaker with medium intensity at conversational pace
```

## Story Mode

Story Mode is available from the reader controls. When enabled, Readr scans the current narration text for configured cue words, searches Freesound, downloads the first result's `preview-hq-mp3`, caches it on-device, and plays 10 seconds under the narration with fade-out.

The Freesound cache is stored in the app cache directory under:

```text
freesound-story/
```

## Notes

- The project uses Jetpack Compose, Hilt, Kotlin coroutines, Room, OkHttp, and PDFBox Android.
- Generated build outputs are not required for source changes and should generally stay out of commits.
- Cloud narration and Story Mode require network access.
