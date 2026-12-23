# Static Analysis Report: Flashcards Android App

## Scope & Method
- **Analysis type:** Static code review only (no build, no runtime execution, no tests executed).
- **Inspected sources/config:** `README.md`, root/app Gradle files, `libs.versions.toml`, manifest, layouts, all Kotlin source files under `app/src/main/java/com/example/flashcards/`.
- **Project shape observed:** Single-module Android app (`app`), 12 Kotlin source files, 2 layouts, 2 locale string resources, no `src/test` or `src/androidTest` source files found.

## Executive Summary
The app is a small single-activity flashcard viewer with Room persistence, a Repository/ViewModel layer, and CSV import via Google Drive/Sheets URL conversion. The core structure is understandable, but there are several confirmed correctness/maintainability issues: broken/misaligned build metadata, missing test coverage, unsafe async/UI state coordination, import behavior gaps (stats not saved, weaker download path), and localization/encoding problems in resources and some source strings.

---

## 1) Project architecture and dependencies

### 1.1 Build configuration is mixed/inconsistent (legacy + unused version catalog)
- **Classification:** Confirmed issue
- **Location:** `build.gradle` (root), `app/build.gradle`, `gradle/libs.versions.toml`, `settings.gradle`
- **Evidence:**
  - Root uses old `buildscript`/`allprojects` repositories and hardcoded plugin versions (`build.gradle:1-24`), e.g. AGP `8.1.2`, Kotlin `1.9.24`.
  - App module uses hardcoded plugin/dependency coordinates (`app/build.gradle:1-62`).
  - `gradle/libs.versions.toml` defines a different stack (AGP `8.13.1`, Kotlin `2.0.21`, core-ktx `1.17.0`, etc.) but is not referenced by the build scripts.
  - `settings.gradle` only sets `rootProject.name` and includes `:app` (no pluginManagement/dependencyResolution centralization shown).
- **Impact:** Confusing source of truth for versions; higher risk of accidental dependency drift, upgrade mistakes, and onboarding friction.
- **How to verify:** Compare declared versions in all three files; run Gradle dependency/plugin resolution and confirm which versions are actually used.

### 1.2 Documentation does not match repository reality
- **Classification:** Confirmed issue
- **Location:** `README.md:10-27, 50-65`
- **Evidence:** README states project root `C:\evg\java\flashc` and APK path under that root; actual workspace is `C:\evg\ai`. README also says "3 sample cards..." while DB prepopulate inserts 1 sample card (`FlashcardDatabase.kt:63-76`).
- **Impact:** Misleads developers/testers; setup and manual verification steps may fail or waste time.
- **How to verify:** Follow README steps from a clean checkout; compare documented paths/behavior with actual project.

### 1.3 Build artifacts are present in the repository workspace
- **Classification:** Improvement opportunity (quality/maintainability)
- **Location:** `app/build/...` (many files observed in project listing, e.g. APKs, intermediates, reports)
- **Evidence:** Glob results include `app/build/outputs/...`, `app/build/reports/...`, `app/build/intermediates/...`.
- **Impact:** Bloats repo, slows searches, risks stale/confusing artifacts being mistaken for current outputs.
- **How to verify:** Inspect repository contents and VCS ignore rules; confirm whether `build/` is intended to be tracked.

### 1.4 Manifest contains legacy/deprecated attribute and unused permission signal
- **Classification:** Potential issue
- **Location:** `app/src/main/AndroidManifest.xml:1-5`
- **Evidence:** `package="com.example.flashcards"` is declared while namespace is also set in Gradle (`app/build.gradle:9`). `INTERNET` permission is declared (needed for download) but there is no network security/config hardening visible.
- **Impact:** Minor manifest drift/deprecation warning; permission is expected, but network behavior should be reviewed for security/cleartext policy needs.
- **How to verify:** Run lint/manifest merge inspection; review network security requirements for target environments.

### 1.5 Dead/legacy code present
- **Classification:** Improvement opportunity
- **Location:** `app/src/main/java/com/example/flashcards/AppBuildConfig.kt`
- **Evidence:** Object `AppBuildCfg` marked "Legacy debug config holder. Not used anymore..."
- **Impact:** Small maintenance noise; can confuse readers about actual config mechanism.
- **How to verify:** Search references to `AppBuildCfg`/`AppBuildConfig`; confirm no usages.

---

## 2) Main application components

### 2.1 UI layer is tightly coupled to data/construction details
- **Classification:** Improvement opportunity
- **Location:** `ui/MainActivity.kt:26-30`, `ui/FlashcardFragment.kt:96-100`, `viewmodel/FlashcardViewModelFactory.kt`
- **Evidence:** Fragment manually constructs DB/DAO/Repository/Factory (`FlashcardFragment.kt:96-100`). MainActivity hardcodes fragment transaction (`MainActivity.kt:27-30`).
- **Impact:** Harder to unit-test UI/ViewModel wiring, replace dependencies, or scale features (e.g., multiple screens, DI, fake repos).
- **How to verify:** Attempt to write ViewModel/UI tests with fake repository; observe construction constraints.

### 2.2 Fragment is overly large and mixes responsibilities
- **Classification:** Confirmed issue (maintainability)
- **Location:** `ui/FlashcardFragment.kt` (whole file; ~900+ lines)
- **Evidence:** One class handles UI binding, gestures, dialogs, language/order prefs, CSV download/import, DB transaction invocation, set management rendering, and state restoration.
- **Impact:** High regression risk; difficult to reason about lifecycle/state interactions and to test individual behaviors.
- **How to verify:** Review method responsibilities/count; attempt targeted unit tests around import, navigation, and set rendering logic.

### 2.3 Inconsistent ViewBinding usage
- **Classification:** Improvement opportunity
- **Location:** `ui/FlashcardFragment.kt:175-189, 957-999, 1002-1024`
- **Evidence:** Some views use binding (`binding.cardText`, `binding.btnLearned`), others use `requireView().findViewById` (`R.id.btnAddSet`, `R.id.setsContainer`).
- **Impact:** Inconsistent style and avoidable null/view lookup errors; reduces benefits of ViewBinding.
- **How to verify:** Inspect usages and confirm IDs exist in `fragment_flashcard.xml`.

---

## 3) Database entities, DAO and migrations

### 3.1 Room schema lacks explicit relationships/indexes for `setId`
- **Classification:** Potential issue
- **Location:** `data/Flashcard.kt:9-17`, `data/CardSet.kt:7-14`, `data/FlashcardDatabase.kt:35-49`
- **Evidence:** `Flashcard.setId` is a plain column (default 1) with no `@ForeignKey`, no index. Migration creates `card_sets` and adds `setId` but no index/FK.
- **Impact:** Orphaned cards possible; slower queries as data grows; integrity relies on app code only.
- **How to verify:** Inspect schema/migration SQL; create cards for missing set IDs and query DB; run Room schema inspection/lint.

### 3.2 Migration/prepopulate behavior has correctness risks
- **Classification:** Potential issue
- **Location:** `data/FlashcardDatabase.kt:31-52, 60-91`
- **Evidence:**
  - Migration inserts default set with `createdAt=${System.currentTimeMillis()}` at migration object creation time (static value per process load).
  - Prepopulate runs in `onOpen` callback and uses `INSTANCE?.let { ... }`; `INSTANCE` is assigned after `build()` returns (`getDatabase()`), so callback may observe `null` depending on open timing.
  - Prepopulate inserts only one sample card, but README claims three.
- **Impact:** Default set timestamp may be unexpected; sample data may never be inserted (empty first-run experience); documentation mismatch.
- **How to verify:** Debug first-run on clean install and breakpoint in `onOpen`; inspect DB contents; compare with README.

### 3.3 DAO contains duplicated/overlapping APIs
- **Classification:** Improvement opportunity
- **Location:** `data/FlashcardDao.kt:21-76`
- **Evidence:** Duplicate delete methods (`deleteSet` vs `deleteSetById`, `deleteAllBySet` vs `deleteCardsBySetId`); unused-looking generic methods (`insert`, `updateCard`); commented legacy query.
- **Impact:** API surface confusion; increases chance of calling wrong method or diverging behavior.
- **How to verify:** Search usages across repository/viewmodel; identify dead/duplicated DAO methods.

### 3.4 Mutable entity field for persisted state
- **Classification:** Potential issue
- **Location:** `data/Flashcard.kt:16`
- **Evidence:** `var isLearned: Boolean = false` (mutable) while object is also shared in in-memory lists.
- **Impact:** In-memory mutation can diverge from DB state and make UI state harder to reason about (especially with async reloads).
- **How to verify:** Trace `markLearned/markUnlearned` in-memory mutation plus DB update and observer reload paths.

### 3.5 TypeConverter allocates Gson per conversion
- **Classification:** Improvement opportunity
- **Location:** `data/StringListConverter.kt:8-15`
- **Evidence:** `Gson()` instantiated on every `fromList`/`fromString` call.
- **Impact:** Minor avoidable overhead and GC pressure on large imports/lists.
- **How to verify:** Profile/import large CSV; inspect converter implementation.

---

## 4) ViewModel business logic

### 4.1 Race condition in set deletion/activation flow
- **Classification:** Confirmed issue
- **Location:** `viewmodel/FlashcardViewModel.kt:35-55, 61-79, 97-107`
- **Evidence:** `deleteSet()` launches a coroutine, calls `repository.clearSetCards/deleteSetWithCards`, then calls `loadSets()` (which launches another coroutine) and immediately reads `_cardSets.value` to compute new active set. `loadSets()` itself also sets active set asynchronously.
- **Impact:** Wrong active set may be selected (stale/null value), UI may load wrong cards, or empty state may appear intermittently.
- **How to verify:** Add logging around coroutine completion order; delete a set with multiple sets present and observe selected set/cards.

### 4.2 Async UI actions trigger stale UI updates
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:309-361`, `ui/FlashcardFragment.kt:258-305`
- **Evidence:** In "Learned/Unlearned" click handler, after launching coroutine and awaiting mark, code calls `reloadAccordingToFilter()` (async VM coroutine) and then immediately calls `showCurrentCard()` for LEARNED/UNLEARNED branch. Observer also renders cards on updates and manages `isReloading`.
- **Impact:** Flicker/stale card display, occasional wrong side/index shown right after action, hard-to-reproduce UI inconsistencies.
- **How to verify:** Instrument logs/timestamps; rapidly mark cards in filtered modes and observe transient wrong card/side.

### 4.3 Card index persistence is global (not per set/filter) and can restore mismatched position
- **Classification:** Potential issue
- **Location:** `viewmodel/FlashcardViewModel.kt:121-140, 168-209`, `ui/FlashcardFragment.kt:72-80, 170-173, 416-421`
- **Evidence:** Index saved as single pref key `last_card_idx`; restored once then `loadUnlearned()`/`loadSets()` async flows load data for active set. No per-set key, no bounds validation against set identity.
- **Impact:** Restored position may point to a different card than expected after set changes/data changes; confusing resume behavior.
- **How to verify:** Switch sets, close/reopen app, or change set sizes; observe which card appears.

### 4.4 Logging is inconsistent and often always-on
- **Classification:** Improvement opportunity
- **Location:** `viewmodel/FlashcardViewModel.kt` (many `Log.d` calls outside `DEBUG_LOGS`, e.g. `deleteSet` flow not guarded, `loadUnlearned`, `markLearned`, `nextCard`) and `ui/FlashcardFragment.kt` (multiple `Log.d` without guards)
- **Evidence:** `DEBUG_LOGS` exists but is not consistently used; some logs always execute.
- **Impact:** Log noise, minor runtime overhead, possible leakage of internal IDs/state in production logs.
- **How to verify:** Search for `Log.d(` and compare with `DEBUG_LOGS` guards; run release build/logcat.

### 4.5 `loadSets()` creates default set but selection logic may be surprising
- **Classification:** Potential issue
- **Location:** `viewmodel/FlashcardViewModel.kt:61-86`, `data/FlashcardDatabase.kt:63-91`
- **Evidence:** `loadSets()` auto-creates set named "1" and activates it when no sets exist. DB prepopulate also targets set 1/sample card. UI also offers manual set creation.
- **Impact:** Users may end up with implicit default set behavior not clearly surfaced; edge cases when DB has cards but no set metadata.
- **How to verify:** Start from empty DB and from migrated/partial DB states; inspect resulting `card_sets` and active selection.

---

## 5) CSV import functionality

### 5.1 Download path lacks HTTP/status/HTML validation used elsewhere
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:584-676` (`downloadAndImport`), `ui/FlashcardFragment.kt:734-776` (`downloadText` unused)
- **Evidence:** `downloadAndImport()` uses `URL(urlToUse).openConnection()` directly and reads text without checking HTTP response code/content type/HTML error pages. A more robust `downloadText()` exists but is not used.
- **Impact:** Google auth/permission/error HTML pages may be imported as "CSV" garbage or produce confusing parse results; failures are less diagnosable.
- **How to verify:** Use a private Google Sheets/Drive link or invalid URL; observe behavior and error message.

### 5.2 Import summary stats are shown but not persisted (Stats screen expects persisted values)
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:618-653`, `ui/FlashcardFragment.kt:464-490`
- **Evidence:** Import dialog displays `summary.records/inserted/updated`, but no `SharedPreferences` write occurs. Stats dialog reads `last_import_records/inserted/updated` from prefs.
- **Impact:** "Last download" stats remain stale/zero despite successful imports; misleading QA/user feedback.
- **How to verify:** Perform an import, then open Stats; compare displayed dialog values vs Stats values.

### 5.3 Import reload ignores current filter and does not reset display state consistently
- **Classification:** Potential issue
- **Location:** `ui/FlashcardFragment.kt:655-666`
- **Evidence:** After import, code logs and calls `viewModel.loadUnlearned()` unconditionally (commented-out reset/show code remains). It does not use `reloadAccordingToFilter()` nor update `currentFilter`.
- **Impact:** User may be switched unexpectedly to "not learned" set after import; visible card/state may be inconsistent until next interaction.
- **How to verify:** Switch to "Learned"/"All" filter, import CSV, observe resulting list/filter label and displayed card.

### 5.4 CSV parser/import has limited validation and observability
- **Classification:** Potential issue
- **Location:** `util/CsvImportUtil.kt:31-88, 90-157`
- **Evidence:**
  - Header matching accepts only columns whose header is exactly `"1"` or `"2"`.
  - No validation for missing side1/side2 columns, duplicate IDs in file, or malformed rows beyond skipping blanks.
  - Logs raw ID with misleading label (`Log.d("ImportTAG", "rawId: setId=$rawId")`).
  - Entire file is read into memory before import.
- **Impact:** Silent partial imports; hard troubleshooting; memory pressure on large files.
- **How to verify:** Import CSVs with duplicate IDs, missing `1/2` headers, malformed quotes, or large payloads; inspect logs/DB.

### 5.5 URL conversion supports common cases but no scheme/host allowlist
- **Classification:** Improvement opportunity
- **Location:** `ui/FlashcardFragment.kt:691-732`
- **Evidence:** `convertDriveLinkToDirect()` converts known Google Drive/Sheets URL patterns; otherwise returns original link. `downloadAndImport()` opens it directly.
- **Impact:** Unexpected URL types may be attempted; behavior depends on network stack and remote content.
- **How to verify:** Test with non-Google HTTPS CSV URL, HTTP URL, and invalid schemes.

---

## 6) Existing error handling

### 6.1 Broad exception swallowing in DB prepopulation
- **Classification:** Confirmed issue
- **Location:** `data/FlashcardDatabase.kt:63-85`
- **Evidence:** `try { ... insert sample ... } catch (_: Exception) { /* Ignore prepopulate errors */ }`
- **Impact:** First-run initialization failures are silently hidden; app may start with empty data and no diagnostics.
- **How to verify:** Force an insert failure (e.g., schema mismatch/mock) and observe absence of surfaced error/log.

### 6.2 User-facing error handling is generic and inconsistent
- **Classification:** Potential issue
- **Location:** `ui/FlashcardFragment.kt:602-675`
- **Evidence:** Download/import catches broad `Exception` and shows raw `e.message`; success/failure dialogs for import are hardcoded English strings.
- **Impact:** Inconsistent UX/localization; technical messages may be unclear or noisy.
- **How to verify:** Trigger timeout/network/parse errors under RU locale; inspect dialog language/content.

### 6.3 No explicit coroutine exception handler for background work
- **Classification:** Improvement opportunity
- **Location:** `viewmodel/FlashcardViewModel.kt` (multiple `viewModelScope.launch` calls), `ui/FlashcardFragment.kt` (`lifecycleScope.launch`)
- **Evidence:** No `CoroutineExceptionHandler` or centralized error state.
- **Impact:** Failures may crash scope-default handlers or be inconsistently surfaced depending on context.
- **How to verify:** Inject repository/DAO exceptions and observe crash vs handled UI behavior.

---

## 7) Existing test coverage

### 7.1 No application unit/instrumentation tests present
- **Classification:** Confirmed issue
- **Location:** `app/src/` (no `test`/`androidTest` source dirs found); `app/build.gradle` (no test dependencies)
- **Evidence:** Source scan found no test files under `app/src`; build script contains no JUnit/AndroidX test dependencies. Only build intermediates reference test artifacts.
- **Impact:** No automated regression protection for DB migration, CSV parsing/import, ViewModel state transitions, or UI behaviors.
- **How to verify:** Run `gradle test` / `connectedAndroidTest`; inspect source tree for test classes.

### 7.2 High-risk logic areas are currently unguarded by tests
- **Classification:** Improvement opportunity
- **Location:** `util/CsvImportUtil.kt`, `data/FlashcardDatabase.kt` (migration), `viewmodel/FlashcardViewModel.kt`, `ui/FlashcardFragment.kt`
- **Evidence:** Core logic (CSV parsing, migration, learned-state transitions, filtering/navigation) is implemented but no tests exist.
- **Impact:** Refactors/fixes are risky; defects like async races are likely to recur.
- **How to verify:** Create test inventory against these classes; confirm absence.

---

## 8) Potential functional defects

### 8.1 "Learned/Unlearned" action in filtered modes can show stale/incorrect card momentarily
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:309-361`
- **Evidence:** After async mark+reload scheduling, code calls `showCurrentCard()` immediately in filtered branches; reload completes later via observer. `isReloading` suppresses some observer resets but not all display races.
- **Impact:** User may briefly see wrong card/side or inconsistent state after marking.
- **How to verify:** In "Not learned" mode, mark several cards quickly; observe intermediate display.

### 8.2 Import result does not update "Last download" statistics
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:464-490, 618-653`
- **Evidence:** Stats read `last_import_*` prefs; import flow never writes them.
- **Impact:** Statistics screen reports incorrect import history.
- **How to verify:** Import a CSV successfully; open Stats immediately.

### 8.3 Import forces "Unlearned" list regardless of current filter
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:655-666`
- **Evidence:** Post-import code always calls `viewModel.loadUnlearned()` and comments indicate uncertainty; no `currentFilter` update.
- **Impact:** Unexpected filter change after import.
- **How to verify:** Set filter to Learned/All, run import, observe list contents/filter button.

### 8.4 Sample-data prepopulation may never run
- **Classification:** Potential issue
- **Location:** `data/FlashcardDatabase.kt:56-91`
- **Evidence:** `onOpen` uses `INSTANCE?.let { ... }` before `INSTANCE` is assigned in `getDatabase()`.
- **Impact:** First-launch app may show empty state instead of demo content promised by README.
- **How to verify:** Fresh install with clean app data; breakpoint/log inside `onOpen` callback.

### 8.5 Set deletion flow can select wrong next active set
- **Classification:** Potential issue (race)
- **Location:** `viewmodel/FlashcardViewModel.kt:35-55`
- **Evidence:** Reads `_cardSets.value` immediately after calling asynchronous `loadSets()`.
- **Impact:** Active set highlight/cards may not match expected remaining set.
- **How to verify:** Create 3 sets, delete active middle set, observe selected set and cards.

### 8.6 Hardcoded/non-localized runtime strings in UI dialogs
- **Classification:** Confirmed issue
- **Location:** `ui/FlashcardFragment.kt:597-606, 618-675, 1026-1084` (examples: "Import Complete", "Delete card set", Russian hardcoded messages)
- **Evidence:** Multiple dialogs/toasts use literal strings instead of string resources; mixed languages.
- **Impact:** Broken localization consistency (especially RU locale) and harder maintenance.
- **How to verify:** Switch app locale to EN/RU and trigger delete/create/import dialogs.

### 8.7 Resource encoding corruption (mojibake) in strings and some code comments
- **Classification:** Confirmed issue
- **Location:** `app/src/main/res/values/strings.xml` (e.g., help/download text around ellipses/arrows), `app/src/main/res/values-ru/strings.xml` (many corrupted characters), `data/FlashcardDatabase.kt` and many comments in ViewModel/Fragment
- **Evidence:** Non-readable mojibake sequences appear in resources and comments (e.g., `D~D...`, `�?�`).
- **Impact:** Broken RU UI text/help content; poor maintainability and potential user confusion. May also indicate encoding/tooling issues.
- **How to verify:** Open RU locale screens/dialogs (Help/Stats/Delete prompts) on device/emulator; inspect files in UTF-8-aware editor.

---

## 9) Potential architectural and maintainability issues

### 9.1 No clear domain/error model for import and repository operations
- **Classification:** Improvement opportunity
- **Location:** `util/CsvImportUtil.kt`, `repository/FlashcardRepository.kt`, `ui/FlashcardFragment.kt`
- **Evidence:** Functions return minimal data or throw generic exceptions; UI parses/handles ad hoc.
- **Impact:** Hard to present precise user errors, test failure modes, or extend import formats/sources.
- **How to verify:** Review error paths for network/parse/DB failures and map to UI messages.

### 9.2 State management is split across ViewModel, Fragment, and SharedPreferences without a single source of truth
- **Classification:** Potential issue
- **Location:** `viewmodel/FlashcardViewModel.kt` (`currentIndex`, `cardOrder`, prefs save/restore), `ui/FlashcardFragment.kt` (`showingSide1`, seen flags, `currentFilter`, `isReloading`, prefs)
- **Evidence:** Navigation/filter/display state is distributed and synchronized manually.
- **Impact:** Increases likelihood of regressions (some already visible in async import/mark flows).
- **How to verify:** Model state transitions on paper/tests; reproduce edge cases around filter switch + mark + import.

### 9.3 Repository layer is thin but duplicates DAO naming confusion
- **Classification:** Improvement opportunity
- **Location:** `repository/FlashcardRepository.kt`, `data/FlashcardDao.kt`
- **Evidence:** Repository mostly forwards calls but also contains transaction methods; DAO has overlapping methods for same operations.
- **Impact:** Unclear ownership of invariants (e.g., set activation, deletion semantics).
- **How to verify:** Trace all call sites for delete/clear/set-active operations and confirm single canonical path.

### 9.4 Missing automated quality gates for this codebase
- **Classification:** Improvement opportunity
- **Location:** Project-wide (no tests; lint reports exist under build but no source test config)
- **Evidence:** No `src/test`/`src/androidTest`; no test deps in `app/build.gradle`.
- **Impact:** Regressions in parsing/migrations/UI logic are likely to slip through.
- **How to verify:** Check CI config (if added later) and run local test/lint tasks.

---

## Prioritized Findings (Top 10)
1. **Confirmed:** No automated tests (`app/src` has no test sources; no test deps).
2. **Confirmed:** Import stats not persisted, but Stats screen reads them (`FlashcardFragment.kt:464-490, 618-653`).
3. **Confirmed:** Import uses weaker download path without HTTP/content validation (`FlashcardFragment.kt:584-617`, unused robust `downloadText()` at `734-776`).
4. **Confirmed:** Post-import forces unlearned reload regardless of active filter (`FlashcardFragment.kt:655-666`).
5. **Confirmed:** Race/stale UI after mark-learned in filtered modes (`FlashcardFragment.kt:309-361`).
6. **Confirmed:** Set deletion/selection race in ViewModel (`FlashcardViewModel.kt:35-86`).
7. **Potential:** DB prepopulate may never execute due to `INSTANCE` null check in `onOpen` (`FlashcardDatabase.kt:56-91`).
8. **Confirmed:** Resource/localization corruption (mojibake) in RU strings and some UI strings (`values-ru/strings.xml`, parts of `values/strings.xml`).
9. **Confirmed:** Build/versioning metadata drift (`build.gradle`, `app/build.gradle`, `libs.versions.toml`).
10. **Potential:** Schema lacks FK/index for `setId` (`Flashcard.kt`, `FlashcardDatabase.kt` migration).

## Notes / Verification Gaps
- I did **not** run Gradle, lint, unit tests, or the app (static analysis only).
- Some issues are classified as **Potential** where runtime/framework behavior depends on timing (Room callback/order of coroutine completion) but code evidence indicates risk.

---

## Answer to your question (RU): какую бесплатную модель лучше использовать для анализа кода на Kotlin и Android Studio

Коротко: **для бесплатного старта лучше всего `DeepSeek-Coder-V2` (или `DeepSeek-V3` если доступен) через бесплатный веб/лимитированный API**, а если нужен именно локально и бесплатно — **`Qwen2.5-Coder 14B` (или 7B, если слабее ПК)**.

Практическая рекомендация по сценариям:
- **Лучшее качество/цена (бесплатно или почти бесплатно):** `DeepSeek`-модели (хороши для Kotlin/Java, понимания Android-кода, поиска багов).
- **Локально (без отправки кода в облако):** `Qwen2.5-Coder 7B/14B` через Ollama/LM Studio. Для Android-проектов 14B обычно заметно лучше 7B, но требует больше RAM/VRAM.
- **Если важна интеграция в IDE:** используйте модель вместе с плагином (Continue / Cody / JetBrains AI proxy-настройки), но имейте в виду, что "бесплатно" часто ограничено лимитами.

Что выбрать именно вам (по простому правилу):
1. **Есть нормальный ПК (16–32 GB RAM, желательно GPU)** → `Qwen2.5-Coder 14B Instruct` локально.  
2. **ПК слабый** → `Qwen2.5-Coder 7B Instruct` локально.  
3. **Нужен максимум качества без настройки железа** → `DeepSeek` (бесплатный тариф/веб) для анализа фрагментов кода.

Важно: для Android-проектов любая модель ошибается на контексте Gradle/Room/жизненном цикле, поэтому лучший результат даёт связка: **модель + запуск lint/tests/сборки** (а не только чтение кода).