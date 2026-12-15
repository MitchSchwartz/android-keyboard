# FUTO Keyboard fork: work spec

Personal fork of `futo-org/android-keyboard` (upstream `master` at `0e47cdaf7`, 2026-12-13).
Goal: better everyday typing quality — fewer unwanted auto-insertions, no "rug pull" on send,
spell-check underlines — without turning prediction off.

## Constraints

- **License (FUTO Source First 1.1-kb):** modifying is allowed for non-commercial use only;
  sharing is allowed only free of charge. Keep all FUTO notices and the payment code.
  If a modified build is shared, add a prominent "modified" notice (README and/or the About screen).
- **Upstreaming:** pull requests need FUTO's contributor agreement (CLA), and FUTO closes PRs
  that clearly rely heavily on AI. Treat this fork as personal unless a change is rewritten
  by hand for upstream.
- **Engine layout:** Latin typing runs through `engine/general/GeneralIME.kt`, which wraps the
  older `latin/inputlogic/InputLogic.java`. Changes below go in `InputLogic`/`Suggest` unless noted.

## Already exists — no work needed

| Want | Where it already is |
|---|---|
| Swipe spacebar to select | Turn Shift on (one tap), then swipe the spacebar: `GeneralIME.onMovePointer` selects when shift is set manually. |
| Turn off autofill/reply chips entirely | Settings toggle "Inline autofill" (`InlineAutofillSetting`). Also removes password-manager chips from the bar, so not the preferred fix (see W2). |
| Keys you're likely to hit next get bigger | "Smart key-hit detection" (`PREF_USE_DICT_KEY_BOOSTING`, on by default; merged from the `hitbox-boosting` branch). |
| Learn from your writing (AI model) | `USE_TRANSFORMER_FINETUNING`, off by default; on-device log of context + typed word + final word. Only matters if the AI model is on. |

## Work items

### P0 — small, high value

**W1. Don't autocorrect on Enter / new line**
- Problem: in chat apps where Enter adds a new line (the app has its own Send button), Enter is
  treated as a word separator and runs autocorrect on the last word.
  (When Enter is the keyboard's Send/Go action, the word is already kept as typed: `InputLogic`, around line 1026, via `finishInput()`.)
- Change: in `Suggest.shouldCodePointAutocorrect` (`latin/Suggest.java:315`) also exclude `Constants.CODE_ENTER`.
  Optional: put it behind a "Autocorrect on Enter" toggle (default off in this fork).
- Done when: typing a misspelled last word then pressing Enter leaves the word as typed;
  space still autocorrects as before.
- Not covered: a word corrected by the *space* typed before the last word. Out of scope.

**W2. Dismiss button for autofill/reply chips**
- Problem: inline suggestions from the phone's autofill service (password manager, app
  quick-replies) replace the menu row when a text box gets focus; they only go away once
  text is entered.
- Change: in `latin/uix/UixManager.kt`, add an X at the right end of the chip row (rendered with
  `inlineSuggestions` around line 712–720). Tapping it sets `inlineSuggestions.value = emptyList()`, which
  brings the menu row back. New chips arrive normally on the next text box (`inputStarted` / `onInputFinishing`).
- Done when: chips show as now; X clears them and restores the menu row; password-manager chips
  still appear on the next login field; clipboard paste chip unaffected.

**W3. Allow system spell-check underlines**
- Problem: `java/res/xml/method.xml:8` sets `android:suppressesSpellChecker="true"`, so on Android 12+
  apps hide the system spell checker's underlines while FUTO is active.
- Change: set it to `false`. It's a static manifest attribute, so this is a build-time choice, not a setting.
- Done when: with the system spell checker on, misspelled words are underlined in apps that
  allow spell check (e.g. Google Messages), and tapping one shows suggestions.
- Risk: the underline menu and the keyboard's autocorrect may disagree. Accept and observe.
- Not in scope: reviving FUTO's own spell checker (`latin/spellcheck/`, commented out in
  `java/AndroidManifest.xml` around lines 60–71). Revisit only if the system checker is poor.

### P1 — medium

**W4. AI model: suggestions only, never autocorrect**
- Problem: the AI model (currently turned off by the user) inserts words too eagerly. In
  `xlm/LanguageModelFacilitator.kt` (around lines 290–312) a word becomes the autocorrect whenever the dictionary
  and the model agree on the top word, regardless of the threshold setting.
- Change: new toggle "Let AI model autocorrect" (default off). When off, the model's words
  still rank in the suggestion bar but `autocorrectWord` is never set from model paths.
- Investigate first: how `autocorrectWord` turns into the "will autocorrect" flag downstream, so
  the dictionary-only autocorrect still works.
- Done when: with the model on and the toggle off, nothing is replaced on space unless the
  dictionary-only path alone would have replaced it.

**W5. Gentler autocorrect level (dictionary path)**
- Context: autocorrect strength values are in `java/res/values/config-auto-correction-thresholds.xml`
  (Modest 0.185, Aggressive 0.067, …).
- Change: add a "Conservative" level with a higher threshold. Pick the value by trial on the phone.
- Open: confirm which setting the user had at "lowest".

### P2 — larger, do after P0/P1

**W6. Personal touch model (learn where you actually tap)**
- Idea: learn the user's per-key tap offset (often low and toward the thumb) and shift key
  centres or hit areas accordingly.
- Data: tap coordinates + the letter that ended up committed. No words or context stored.
  Learn only from strong signals (typed letter → backspace → different letter; accepted correction).
- Integration points to study: `keyboard/KeyDetector.java`, `keyboard/ProximityInfo.java`,
  `keyboard/internal/TouchPositionCorrection.java` (today: fixed per-row values from layout XML),
  and the existing "Smart key-hit detection" boosting, which it must not fight.
- Start with a short research spike: read how proximity info reaches the native decoder, then
  decide between adjusting key centres (simple) and per-key Gaussian models (better, more work).

**W7. Optional: private correction log for tuning (defer)**
- Only if tuning W4–W6 needs data. Store typo → final-word pairs only, no context, on-device,
  capped size, auto-expire, one-tap clear. Off by default.

## Upstream branches review (2026-12-15)

Fork has all 22 upstream branches. Ten have commits not in `master`; none carry a useful,
unshipped feature for this work.

| Branch | Status | Verdict |
|---|---|---|
| model-metadata, lm-2-finetuning-whisperggml, zh, theming, inputfix, ja, issue-templates, settings-search, wordstyles, hitbox-boosting, atl | 0 commits outside master | Delete |
| swipe (62), multiswipe (54) | Code identical to master's squashed "Swipe library integration" merge; multiswipe is a subset of swipe | Delete |
| main | Single unrelated "Initial commit" (2024) | Delete |
| lm-2, lm-2-finetuning, language_model_experiments | 2023–24 AI-model experiments, ~1,400+ commits behind, superseded | Delete or ignore |
| voiceperf | 2 commits: voice input thread-count test | Ignore |
| trie-js-dumping | 1 commit: debug tooling | Ignore |
| mozcdbg | 2 commits (2026-12-12): Japanese engine logging | Ignore |
| withextractedtextworkaround | 1 commit (2026-10-16): "Enable SupportsNonComposing for all" — a text-field compatibility workaround | Watch; might matter if some app misbehaves |

## Build environment (not set up yet)

- JDK + Android SDK (compileSdk 35, minSdk 24) + NDK `28.2.13676358`.
- Recursive submodule clone needs: `gitlab.futo.org` (libs, voice models, translations, themes,
  large resources), `github.com` (layouts), `huggingface.co` (futo-swipe model, LFS).
- SDK/NDK downloads need `dl.google.com`; this cloud session's network does not allow it or
  `gitlab.futo.org` / `huggingface.co` today.
- Build: `./gradlew assembleUnstableDebug`. Testing is on the user's phone (sideload APK).
