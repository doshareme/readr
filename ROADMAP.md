# Readr Roadmap

Planning baseline: **Readr 1.1.1 (versionCode 3)** — December 2026.
Target windows are quarterly planning estimates, not release commitments.

## Where Readr stands today (1.1.1)

- **Library and formats:** PDF, EPUB, Word, text, HTML, XML and comic archives (CBZ/CBR); on-device OCR for scans and comics; covers and thumbnails, library search/filter, reading progress, highlights, notes and document search.
- **Reading experience:** page themes (Original, Paper, Sepia, Mint, Dark, Night), scroll or paged layouts, single/dual/auto pages, fit width/page, flip/cover/slide page turns, margins, glass edges, orientation, brightness, auto-hide controls, keep-screen-on, volume-key page turns, and wave/tilt/flip hands-free controls. Settings can be global defaults or per book.
- **Narration:** on-device voices via Pocket-TTS and Phonon (downloadable Play asset packs); speech rate, Research Paper Mode, OCR mode and page-furniture filtering; background playback with media controls. Rumik cloud narration and Story Mode exist but are hidden in release builds (`readr.cloudVoice=false`, `readr.storyMode=false`), and cloud calls currently go directly from the app with build-time keys.
- **On-device AI:** document summaries through ML Kit GenAI Summarization (Gemini Nano on supported devices) and page-grounded Ask using Qwen3.5-4B via LiteRT-LM (split asset packs, ~8 GB RAM devices).
- **Not built yet:** accounts, cloud sync, subscriptions/billing, store content and cloud vision pipelines.

## Product principles

1. **Local-first stays free.** Reading, local narration, highlights, search and core customization never require an account, a subscription or a network connection.
2. **Cloud is opt-in and server-brokered.** Provider keys never ship in the APK. Cloud models are reached through Readr's gateway with per-user auth, quotas and metering.
3. **On-device is the fallback.** Every cloud capability has a clear offline or on-device path, and the app tells the reader when it is using the cloud.
4. **Subscriptions fund inference; the store funds creators.** Cloud narration and vision are paid for by plans and store purchases, not by degrading the free reader.
5. **Ship behind flags, then widen.** Extend the existing `readr.cloudVoice` / `readr.storyMode` pattern to billing, store and cloud-comics flags, with internal and closed-track betas before GA.
6. **Measure model quality in the open.** Panel detection, OCR, speaker attribution, narration naturalness and cost per session are release gates, not afterthoughts.

## Roadmap at a glance

| Release | Target | Headline | Main outcomes |
| --- | --- | --- | --- |
| **1.2** | Q1 2027 | Customize + foundations | Deeper reader/library customization; optional accounts, sync  and cloud gateway in place; cloud narration in closed beta |
| **1.3** | Q2 2027 | Readr plans + expressive cloud narration | Google Play subscriptions (Free / Plus / Pro); cloud voices, pronunciation controls, Story Mode return, drama-mode beta |
| **1.4** | Q3 2027 | Cloud models for comics & drama | Cloud vision for panel detection, bubble OCR and speaker attribution; full-cast audio drama; long-context cloud summaries and Ask |
| **1.5** | Q4 2027 | In-app bookstore | Storefront, samples, purchases, offline library and publisher catalog for ebooks, comics and serialized drama |

Bookstore content, legal/DRM and catalog work starts in **Q1 2027** in parallel; the storefront ships after billing and cloud reading features are proven.

---

## 1.2 — Customize + foundations (Q1 2027)

**Goal:** Make Readr feel personal and put the commercial/cloud plumbing behind flags.

### More customization

- **Reflowable text engine** for EPUB, HTML, TXT and Word: true text rendering with font family (bundled open-source fonts), font size, line height, letter spacing, alignment/justification, hyphenation and page margins. PDFs and comic pages keep the image-based renderer.
- **Theme studio:** build custom light/dark page themes, save presets, import/export and share theme files. Existing themes remain; per-book and global defaults continue to apply.
- **Reading controls:** customizable tap zones, remappable hardware/volume-key actions, haptic styles, page-turn duration and a page-curl effect alongside Flip/Cover/Slide.
- **Library personalization:** custom shelves/collections and tags, grid/list density, manual cover overrides and saved sort rules.
- **Backup and restore:** export/import all settings, themes and annotations locally; account-backed sync arrives with accounts below.

### Foundations

- **Optional accounts:** Google sign-in, with a local-only path that never prompts existing users. Account creation is framed as enabling sync, plans and store purchases.
- **Sync v1:** settings, reading positions, annotations and shelves synced across devices for signed-in users; end-to-end encryption in transit and at rest.
- **Cloud model gateway:** server-side broker for TTS (and later LLM/vision) with user auth, quotas, metering, caching, retries and provider abstraction. Retire direct client API keys.
- **Entitlement service:** single source of truth for plan and purchase entitlements, with offline cache/grace handling.
- **Cloud narration closed beta:** existing Rumik pipeline plus provider evaluation, behind an allowlist for Plus/Pro trials before billing launches.
- **Feature flags:** `readr.billing`, `readr.store`, `readr.cloudComics` and related flags default off in release branches.

**Exit signals:** sync success rate and conflict rate are understood; cloud beta meets latency/cost targets; no regression in cold start or local-only usage; customization adoption measured by settings changes per active reader.

---

## 1.3 — Readr plans + expressive cloud narration (Q2 2027)

**Goal:** Launch sustainable subscriptions and turn cloud narration into a premium, expressive experience.

### Subscription plans

- **Google Play Billing:** Free, Plus and Pro tiers, monthly and annual options, free trials, localized pricing, promo codes, restore purchases, and server-side receipt validation. Handle grace periods, account hold and cancellation cleanly.
- **Plan shape (quotas validated in beta):**

| Capability | Free | Plus | Pro |
| --- | --- | --- | --- |
| Local reading, library, core customization | Included | Included | Included |
| On-device voices (Pocket-TTS, Phonon) | Included | Included | Included |
| On-device summaries and Ask | Included | Included | Included |
| Cloud narration | Limited monthly sample | Included minutes | Larger allowance, priority queue |
| Story Mode ambience | — | Included | Included |
| Pronunciation lexicon / saved voice presets | Basic | Included | Included |
| Cloud summaries and Ask (long context) | — | Included | Higher limits |
| Drama mode (multi-voice cast) | — | Beta / limited | Included |
| Cloud comics vision (panels, bubbles, recaps) | — | — | Included |
| Store perks | — | Member pricing / credits | Credits and early access |

- **Usage transparency:** visible cloud minutes/tokens, low-balance warnings, automatic fallback to on-device voices, no surprise overage charges, and easy cancellation.
- **Entitlements everywhere:** plan status, restore and upgrade flows surfaced in settings, reader tools and store.

### Cloud narration GA

- **Expressive cloud voices:** broader voice library (accents, ages, styles), previews, per-book defaults and project-wide defaults; streaming chunks with low-latency queuing and multi-provider failover.
- **Pronunciation tools:** custom pronunciation dictionary and per-word overrides, with optional series/book lexicon.
- **Drama mode (beta):** detect dialogue vs narration, assign a cast (narrator + characters), let the reader override casting and pronunciation, and apply emotion/pacing direction. Start with English and explicit opt-in.
- **Story Mode returns:** licensed ambience and sound cues instead of preview-only samples, with volume/fade controls and per-book opt-out.
- **Cost and quality controls:** provider routing, response caching, per-plan fair-use caps and dashboards for cost per narrated minute.

**Exit signals:** trial-to-paid conversion and churn within target ranges; gross margin per cloud minute positive after plan pricing; cloud narration completion rate and time-to-first-audio meet targets; free-tier retention unaffected.

---

## 1.4 — Cloud models for comics & drama (Q3 2027)

**Goal:** Make Readr clearly better than generic readers for comics and dramatic/scripted content.

### Comics pipeline

- **Vision preprocessing:** page and panel detection, reading order for LTR, manga/RTL and vertical webtoon layouts, with optional manual correction.
- **Bubble understanding:** speech-bubble detection and OCR, text grouping, speaker attribution/diarization, and a reviewable narration script. Cloud OCR handles stylized lettering and low-quality scans that on-device OCR misses.
- **Panel narration:** tap a bubble or panel to narrate from there; auto-advance synced to audio with optional highlight/zoom; cache per-panel audio for offline replay after processing.
- **Comic intelligence:** scene/character-aware cloud summaries, "previously in this series" recaps, character and relationship guides, and page/series-grounded Ask using long-context cloud models.
- **Privacy controls:** explicit per-document cloud consent, page-range selection, retention controls and a statement that user documents are not used to train models.

### Drama and audio narration

- **Full-cast audio drama:** narrator plus character voices with casting memory across a series, direction tags (tense, whisper, comedic, action), pacing, and ambience/SFX cues from Story Mode.
- **Scripted/stage/novel support:** separate dialogue from stage directions and speaker labels automatically; let readers edit a cast list and re-render scenes.
- **Long-context cloud AI:** chapter/book recaps, character timelines, and Ask across the whole document (not just the visible page), with citations back to pages.

### Platform

- **Model router:** policy-driven choice between cloud and on-device models based on feature, plan, network, device capability, privacy choice and cost; graceful fallback and batch processing for whole-book jobs.
- **Quality gates:** human-reviewed eval sets for panel detection, OCR word error rate, speaker attribution accuracy, narration naturalness and latency; manual correction UI is always available.
- **Abuse and cost protection:** per-feature quotas, job queues, model-provider arbitrage, caching, and the same metering/entitlement layer as 1.3.

**Exit signals:** percentage of comic pages narrated without manual correction; OCR/attribution accuracy on eval sets; cost and wall-clock time per issue; drama-mode completion and D30 retention among Pro users.

---

## 1.5 — In-app bookstore (Q4 2027)

**Goal:** Let readers discover, sample, buy and listen to ebooks, comics and serialized drama inside Readr, with the cloud reading experience as the differentiator.

### Storefront

- Home shelves (curated, new, free, genres), search, title detail pages with previews/samples, wishlist, and localized pricing.
- Genre focus: comics/manga/webtoons and serialized drama/scripts alongside ebooks, matching the 1.4 capabilities.
- TTS sample button on every store title; "Continue listening" and cross-device progress for signed-in readers.

### Commerce and fulfillment

- **Payments:** Google Play Billing for single titles, bundles and chapter unlocks; Plus/Pro credits and member pricing; receipt validation, refunds and restore across devices.
- **Catalog and ingestion:** backend catalog service and ingestion pipeline for EPUB, CBZ and CBR with metadata, covers, reading-order checks and regional availability.
- **Downloads and library:** download manager with resumable/offline storage, purchase entitlements synced to the library, and separation from user-imported files.
- **Content protection:** per-title DRM or watermarking, device limits and clear license terms; never apply DRM to files the reader imported themselves.
- **Publisher operations:** partner onboarding and title submission first; self-serve publisher/author portal after launch.

### Content strategy

- Launch with public-domain catalogs, independent publishers and comics/drama partners; start partnership, rights, tax and Play policy work in Q1 2027.
- Phased regional catalogs and currencies rather than a worldwide launch on day one.
- Post-launch: recommendations, reviews/ratings, reading lists/book clubs and direct publishing.

**Exit signals:** store conversion and refund rate; sample-to-purchase rate; sell-through of subscription credits; fulfillment failure rate below target; store titles using cloud narration/drama at or above overall app rate.

---

## Sequencing and dependencies

- **Accounts, entitlements and gateway (1.2)** are prerequisites for billing (1.3), cloud model usage (1.3–1.4) and store purchases (1.5).
- **Subscriptions (1.3) come before heavy cloud workloads (1.4)** so inference costs are funded and usage can be metered before full-cast and comic-vision features scale.
- **Reflowable text (1.2)** is reused by store EPUB titles and typography; custom themes and shelves support the store library experience.
- **Cloud narration (1.3) precedes comics/drama (1.4)** because cast assignment, dialogue attribution and panel scripts reuse the TTS gateway, voice presets and quota system.
- **Store work begins in parallel in Q1** (catalog service, rights, DRM, publisher talks) but ships after the cloud differentiators are ready, so launch titles are not sold on a generic reader.
- **Flags and staged tracks** (internal → closed → open beta) gate each pillar; 1.1.1 users never see unfinished store or billing surfaces.

## Cross-cutting risks and mitigations

| Risk | Mitigation |
| --- | --- |
| Cloud inference gross margin turns negative | Quotas, caching, per-plan fair use, provider arbitrage, on-device default, cost dashboards per feature |
| Comic OCR/panel detection quality varies by genre and scan | Build genre-diverse eval sets, expose manual correction, fall back to on-device OCR, ship beta per genre |
| Content licensing and DRM take longer than engineering | Start partnerships in Q1, launch with public domain/indie first, phase regions, defer self-serve publishing |
| Account and entitlement edge cases (offline, refunds, grace) | Server-authoritative entitlements with local cache, thorough Play Billing test matrix, restore flows in every entry point |
| Privacy concerns about uploading documents | Explicit consent per document/page range, retention and deletion controls, no training on user content, visible cloud/on-device indicator |
| App size and model download friction | Keep on-demand asset packs and store downloads separate from the base APK; show storage needs before download |
| Play policy and compliance | Use Play Billing for digital goods, maintain Data Safety disclosures, content ratings and regional tax compliance |

## Open decisions

- Pricing, trial length and exact quota numbers for Free / Plus / Pro.
- Build vs buy for expressive TTS, vision/OCR and cloud LLM providers; how many providers to keep for failover.
- Whether certain cosmetic customization packs (themes/fonts) are included in plans, sold separately, or always free.
- Account scope: Google sign-in only at launch, or email/anonymous upgrade paths as well.
- DRM approach for store titles and whether store content is downloadable as standard EPUB/CBZ files or app-bound packages.
- Store launch regions, initial catalog size and the first set of publishing partners.

## Guardrails (not planned)

- Forced sign-in, ads, or paywalling local reading, on-device voices, highlights or basic accessibility.
- Uploading a reader's library or documents to the cloud without explicit, per-action consent.
- Putting model-provider API keys or unrestricted endpoints in the APK.
- Applying DRM or store locks to documents the reader already owns and imports.
