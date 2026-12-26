# Google Play Release Compliance Audit — Phase 1 (Read-Only)

**Project:** RaqeemKmp (`org.mohtech.app`)  
**Audit Date:** 2026-12-21  
**Account Type:** New Personal Google Play Developer Account  
**Scope:** Gradle build files, source & merged `AndroidManifest.xml`, dependencies/local AARs, `shared/src/**`, `androidApp/src/**`, `docs/legal/**`, `MARKETING_AND_STORE_KIT.md`, and `README.md`.

---

## Summary Counts

| Severity | Count | Key Highlights |
|---|---|---|
| **BLOCKER** | 5 | Release signing not configured; Compose `ui-tooling` `PreviewActivity` exported in release; placeholder `app_name` (`RaqeemKmp`); placeholder support email + visible "Developer Note" banners in legal docs/UI; no live HTTPS Privacy Policy URL |
| **WARNING** | 10 | `RECORD_AUDIO` Data Safety disclosure & rationale; `alpha` Material3 dependency; stale build intermediates & 131.65 MB uncompressed ONNX asset; deprecated status/nav bar color attrs + unused splash theme; Arabic-only hardcoded RTL / no `values-ar/strings.xml`; `clearAllLocalData()` misses receipts, cached reports & `AppPreferences`; copy drift (`JSON` vs SQLCipher, `whisper.cpp` vs `sherpa-onnx`, Bank SMS marketing claim with no UI); no clickable legal link during onboarding; launcher icon points to drawable instead of adaptive mipmap; mixed marketing asset versions |
| **OK** | 14 | `minSdk=24`, `targetSdk=37`, `compileSdk=37` (exceeds API 36 minimum); zero cloud/analytics/ad/network SDKs; no `INTERNET` or sensitive SMS/camera/contacts/location/AD_ID permissions; `allowBackup="false"`; minification & resource shrinking enabled; 64-bit `arm64-v8a` ABI supported; no committed secrets/keystores; no debuggable flag in release; no accounts/login/IAP/ads; in-app legal dialogs & financial disclaimer present; native debug symbols zip generated |

> **What differs from older guides / prompt defaults:**  
> As of **August 31, 2026**, Google Play requires new apps and updates on phones/tablets to target **Android 16 (API level 36)** or higher ([Target API level requirements](https://support.google.com/googleplay/android-developer/answer/11926878)). This project sets `targetSdk = 37` and `compileSdk = 37`, so it already exceeds the minimum. Additionally, **Android Developer Verification** requires identity verification and **package name registration** linked to your signing key ([Play Console Help](https://support.google.com/googleplay/android-developer/answer/10144311) / Android Developer Verification console settings). For new personal accounts, Google Play requires at least **12 testers opted in continuously for 14 days** before applying for production access ([App testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)).

---

## 1. App Identity

| Item | Status | Value | Source Reference |
|---|---|---|---|
| `applicationId` | **OK** | `org.mohtech.app` | `androidApp/build.gradle.kts:23,27` (shared namespace `org.mohtech.app.shared` at `shared/build.gradle.kts:24`) |
| `versionCode` / `versionName` | **OK** | `1` / `"1.0"` (desktop `packageVersion = "1.0.0"`) | `androidApp/build.gradle.kts:30-31`, `desktopApp/build.gradle.kts:25` |
| `minSdk` / `targetSdk` / `compileSdk` | **OK** | `24` / `37` / `37` | `gradle/libs.versions.toml:3-5` |
| App Name (`app_name`) | **BLOCKER** | `"RaqeemKmp"` (dev placeholder; no localized `values-ar/strings.xml`) | `androidApp/src/main/res/values/strings.xml:2`, `androidApp/src/main/AndroidManifest.xml:11` |
| Supported Languages | **WARNING** | Arabic-only hardcoded RTL (`LayoutDirection.Rtl`); no `values-ar/strings.xml`, no `android:localeConfig`, Compose resources contain only `drawable/` and `font/cairo.ttf` | `shared/src/commonMain/kotlin/org/mohtech/app/core/theme/Theme.kt:43`, `RollingNumberTicker.kt:110` |

---

## 2. Permissions (Source & Merged Manifests)

Manifests inspected:
- `androidApp/src/main/AndroidManifest.xml` (lines 1–37)
- `shared/build/intermediates/merged_manifest/androidMain/processAndroidMainManifest/AndroidManifest.xml` (no permissions)
- `shared/libs/sherpa-onnx-2.0.3.aar!/AndroidManifest.xml` (no permissions; `minSdkVersion="21"`)
- `androidApp/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml` (lines 1–107)
- `androidApp/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml` (lines 1–109)
- `androidApp/build/intermediates/bundle_manifest/release/processApplicationManifestReleaseForBundle/AndroidManifest.xml` (stale — see Technical Release Checks)

| Permission | Origin | Status | Purpose & Google Play Policy Impact |
|---|---|---|---|
| `android.permission.RECORD_AUDIO` | App (`androidApp/src/main/AndroidManifest.xml:5`, merger line 111) | **WARNING** | Used for offline voice expense entry (`MainActivity.kt:135,142`; `AndroidWhisper.kt:48,57-91`). Dangerous runtime permission. Requires clear in-app rationale and conservative Play Console Data Safety disclosure stating audio is processed on-device only and not shared ([Data Safety](https://support.google.com/googleplay/android-developer/answer/10144311)). |
| `android.permission.VIBRATE` | App (`androidApp/src/main/AndroidManifest.xml:6`, merger line 115) | **OK** | Normal permission used for tactile haptics (`AndroidRaqeemHaptics.kt:21-39`). |
| `org.mohtech.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Library `androidx.core:core:1.18.0` (merger lines 418–436) | **OK** | Standard signature-level internal AndroidX permission. |

**Not declared or merged (OK):** `INTERNET`, `ACCESS_NETWORK_STATE`, `READ_SMS`, `RECEIVE_SMS`, `READ_CONTACTS`, `CAMERA`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES`, `ACCESS_*_LOCATION`, `POST_NOTIFICATIONS`, `QUERY_ALL_PACKAGES`, `AD_ID`.

---

## 3. Dependencies & SDKs (Conservative Assessment)

No cloud, analytics, crash-reporting, ad, payment, auth, or HTTP client SDKs were found (`Firebase`, `Crashlytics`, `Sentry`, `AdMob`, `Billing`, `AdvertisingId`, `OkHttp`, `Ktor`, `Retrofit`, `WebView` are all absent).

| Library / Artifact | Source | Data Collected / Shared | Status |
|---|---|---|---|
| `shared/libs/sherpa-onnx-2.0.3.aar` (`libonnxruntime.so`, `libsherpa-onnx-*.so`) | `shared/build.gradle.kts:44` | Processes microphone audio locally on-device. No `INTERNET` permission in manifest; no third-party data sharing. | **OK** (disclose on-device audio processing conservatively in Privacy Policy / Data Safety) |
| `app.cash.sqldelight:2.4.1`, `net.zetetic:sqlcipher-android:4.21.0`, `androidx.sqlite:sqlite:2.7.1`, `org.xerial:sqlite-jdbc:3.47.2.0` (JVM only) | `gradle/libs.versions.toml`, `shared/build.gradle.kts` | Local encrypted database storage on-device only. No external transmission. | **OK** |
| `kotlinx-datetime:0.7.1`, `kotlinx-serialization-json:1.7.3`, `kotlinx-coroutines-{swing,test}:1.11.0` | `gradle/libs.versions.toml` | Utility libraries. No data collection/sharing. | **OK** |
| `composeMultiplatform:1.12.2`, `androidx.activity:activity-compose:1.13.0`, `androidx.core:core-ktx:1.19.1` (merger resolved `core:1.18.0`), `androidx.core:core-splashscreen:1.0.1`, `androidx.appcompat:appcompat:1.8.0`, `lifecycle-{viewmodel,runtime}-compose:2.11.0` | `gradle/libs.versions.toml`, `androidApp/build.gradle.kts:17` | UI/lifecycle libraries. No telemetry or third-party sharing. | **OK** |
| `material3:1.12.0-alpha03` | `gradle/libs.versions.toml` | Alpha pre-release UI dependency; stability risk for production release. | **WARNING** |
| `compose.uiTooling` (`ui-tooling`) | `shared/build.gradle.kts` (`commonMain.dependencies`) | Leaks debug `PreviewActivity` components into the **release** merged manifest (`android:exported="true"`) and packages `META-INF/androidx.compose.ui_ui-tooling.version` into `androidApp-release.aab`. | **BLOCKER** |

---

## 4. Data Flows, Accounts & Legal Readiness

### Local Data Storage (**OK** / **WARNING**)
- **Expenses & ledger:** SQLCipher-encrypted SQLite database (`PlatformExpenseStorage.android.kt:55-61`).
- **Receipt images:** Compressed JPEGs saved via `ActivityResultContracts.GetContent("image/*")` (`MainActivity.kt:35-36,114`) into `filesDir/receipts/` (`PlatformReceiptStorage.android.kt:30`). No `CAMERA` or storage permission needed.
- **Voice temp file:** Raw 16 kHz PCM temporarily written to `cacheDir/raqeem_voice_temp/session_voice.pcm` (`VoicePlaybackController.android.kt:23-24,185-206`), cleaned via `clearSessionAudio()` / `cleanupStaleTempFiles()`.
- **Exported reports:** Pure-Kotlin `.xlsx` (`XlsxWriter.kt`) and Android `PdfDocument` (`PdfReportWriter.android.kt`) written to `cacheDir/reports/` (`androidApp/src/main/res/xml/file_paths.xml:3`) and shared via `FileProvider` (`AndroidManifest.xml:26-34`, `MainActivity.kt:146-158`).
- **WARNING — Incomplete wipe in `clearAllLocalData()`:** `ExpenseViewModel.kt:1427-1452` clears `raqeem_voice_temp` and SQLite (`SqlDelightExpenseStorage.kt:77-83`, cascades allocations/settlements), **but does not delete** `filesDir/receipts/`, `cacheDir/reports/`, or `AppPreferences`.

### Network, Accounts, Payments, Ads, Children (**OK**)
- **Network/Backend:** Zero network/API calls, no endpoints, no `INTERNET` permission. Only XML namespace URIs (`schemas.openxmlformats.org`, `schemas.android.com`) exist.
- **Accounts & Login:** None. No registration, authentication, cloud sync, or backend. Therefore, **Google Play's account-deletion web link requirement** ([Account Deletion](https://support.google.com/googleplay/android-developer/answer/13327111)) does not trigger an account-deletion flow—we will document explicitly in `04-account-deletion.md` that the app has no accounts (while ensuring in-app local data wipe is complete).
- **Ads / IAP / Subscriptions:** None. No Advertising ID (`AD_ID`) usage.
- **Children:** Personal finance utility; no child-targeting code (`docs/legal/privacy-policy.md:36-37`).

### In-App Privacy Policy & Support Email (**BLOCKER** / **WARNING**)
- **BLOCKER — Placeholder support email & visible developer notes:**
  - `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/tabs/LegalDialogs.kt:133-134` (`support@raqeem.app`)
  - `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/tabs/SettingsTab.kt:352` (`support@raqeem.app`)
  - `docs/legal/privacy-policy.md:1,6,43,49,89` and `docs/legal/privacy-policy.html:7,131,167,169,177,213,215` (visible `Developer Note` / `ملاحظة للمطور قبل النشر` banner)
  - `docs/legal/terms-of-use.md:1,6,34,40,61` and `docs/legal/terms-of-use.html:7,130,154,156,164,188,190` (visible developer note banner)
- **BLOCKER — No live HTTPS Privacy Policy URL:** `docs/legal/privacy-policy.html` exists only locally; no hosted URL appears in code or config. Google Play requires a publicly accessible, login-free HTTPS Privacy Policy URL ([User Data Policy](https://support.google.com/googleplay/android-developer/answer/10144311)).
- **WARNING — No clickable Privacy/Terms link during onboarding:** `OnboardingScreen.kt:833-835` shows only a static summary card; legal dialogs are currently reachable only inside Settings.

---

## 5. Technical Release Checks

| Check | Status | Details & Reference |
|---|---|---|
| Release `signingConfigs` | **BLOCKER** | Not configured in `androidApp/build.gradle.kts:40-49`. Existing `androidApp/build/outputs/bundle/release/androidApp-release.aab` (117.5 MB, Dec 6 2026) has no `META-INF` signature files; `androidApp-release-unsigned.apk` (83.1 MB, Dec 3 2026) is unsigned and stale (still bundles `libwhisper.so`). |
| Exported debug `PreviewActivity` in release | **BLOCKER** | `merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml:57-62` exports both `org.jetbrains.androidx.compose.ui.tooling.PreviewActivity` and `androidx.compose.ui.tooling.PreviewActivity` (`android:exported="true"`). Caused by `ui-tooling` leaking into release classpath. |
| Minify & Shrink | **OK** | `isMinifyEnabled = true`, `isShrinkResources = true` (`androidApp/build.gradle.kts:42-43`); `proguard-rules.pro` (lines 1–21) preserves native methods, `sherpa-onnx`, and `sqlcipher`, and strips `android.util.Log`. |
| Secrets / Keystores | **OK** | None committed. `.gitignore:25-33` ignores `*.jks`, `*.keystore`, `key.properties`, `*.bin`, `*.onnx`, `models/`. `local.properties` has only `sdk.dir`. |
| 64-bit ABI support | **OK** | `abiFilters += listOf("arm64-v8a")` (`androidApp/build.gradle.kts:32-34`). Release AAB contains `base/lib/arm64-v8a/` (`libandroidx.graphics.path.so`, `libonnxruntime.so`, `libsherpa-onnx-c-api.so`, `libsherpa-onnx-cxx-api.so`, `libsherpa-onnx-jni.so`, `libsqlcipher.so`). |
| Stale intermediates & AAB asset size | **WARNING** | `bundle_manifest/release/.../AndroidManifest.xml` is stale (`allowBackup="true"`, old theme/icon). `androidApp/src/main/assets/sherpa-fastconformer-ar/model.int8.onnx` is **131.65 MB** uncompressed with `noCompress += listOf("ort", "onnx")` (`androidApp/build.gradle.kts:59-61`). Run a clean rebuild before upload and confirm base module < 200 MB. |
| `android:debuggable` / cleartext / `allowBackup` | **OK** | `debuggable` absent in release merged manifest. No `usesCleartextTraffic` or `networkSecurityConfig` (no network). `allowBackup="false"` (`AndroidManifest.xml:9`, release merged manifest:22). Consider adding `dataExtractionRules` for Android 12+ device transfer hygiene. |
| Exported components (non-tooling) | **OK** | `MainActivity` (`exported="true"`, launcher); `FileProvider` (`exported="false"`, `grantUriPermissions="true"`, paths restricted in `file_paths.xml:3-4`); `ProfileInstallReceiver` (`exported="true"`, protected by `android.permission.DUMP`). |
| Edge-to-edge theme attrs & unused splash theme | **WARNING** | `androidApp/src/main/res/values/themes.xml:6-7` sets deprecated `android:statusBarColor` / `android:navigationBarColor` (ignored on API 35+). `Theme.Raqeem.Starting` (`themes.xml:12-16`) is unused in `AndroidManifest.xml`. |
| Native debug symbols | **OK** | `androidApp/build/outputs/native-debug-symbols/release/native-debug-symbols.zip` (540 KB) exists (regenerate on clean signed release build). |

---

## 6. Policy Risk Scan

| Finding | Status | Reference |
|---|---|---|
| **Bank SMS parsing claim without shipped UI** | **WARNING** | `MARKETING_AND_STORE_KIT.md:62-63,146-147` advertises Bank SMS parsing (Bank of Palestine, Al Rajhi, CIB, SNB). `ExpenseIntent.ParseBankSms` (`ExpenseContract.kt:125`, `ExpenseViewModel.kt:702`) has **no UI callers** and no SMS permissions. Claiming unshipped features violates Play's Misleading Claims policy; remove from store listing or clarify as manual text paste. |
| **Technical copy drift in app & docs** | **WARNING** | `OnboardingScreen.kt:835` states JSON storage, while Android uses SQLCipher-encrypted SQLite (`PlatformExpenseStorage.android.kt:55-61`). `README.md:19-20,74-96` and `SettingsTab.kt:351` cite `whisper.cpp` (~35 MB), while the app ships `sherpa-onnx` / FastConformer (~125–131 MB ONNX). |
| **Superlative / "official" wording** | **WARNING** | `MARKETING_AND_STORE_KIT.md:36` claims `"الأول من نوعه"` ("first of its kind"); `ReportsTab.kt:305` says `"ملفات رسمية متوافقة مع Excel"` ("official Excel-compatible files"). Tone down to avoid deceptive/superlative wording flags. |
| **Launcher icon references drawable instead of adaptive mipmap** | **WARNING** | `AndroidManifest.xml:10,12` uses `@drawable/ic_launcher_mark` even though `mipmap-anydpi-v26/ic_launcher.xml` exists. |
| **Mixed marketing asset versions** | **WARNING** | `docs/marketing/` contains mixed v1/v2/v3 screenshots, `feature_graphic_1024x500.jpg`, `v3.png`, and `test_recorded.webm`. Curate final assets carefully before uploading. |
| **Financial disclaimer** | **OK** | Present in `LegalDialogs.kt:100` and `docs/legal/terms-of-use.md:14-16`. |

---

## QUESTIONS FOR THE DEVELOPER

Before I generate the Phase 2 documents (`/play-release/02-*.md` through `09-final-checklist.md`) or propose Phase 3 diffs, please confirm the following facts that cannot be determined from the repository:

1. **Developer / Publisher identity:** What is your legal name (or developer display name) as it will appear on Google Play?
2. **Real contact/support email:** What monitored email address should replace the placeholder `support@raqeem.app` in the Privacy Policy, Terms of Use, Store Listing, and in-app Settings/Legal dialogs?
3. **Privacy Policy hosting URL:** What live HTTPS URL (e.g., GitHub Pages URL) will host `privacy-policy.html` (and `terms-of-use.html`)?
4. **App display name:** What exact app name should appear on the launcher and Play Store (e.g., Arabic `"رقيم"` and English `"Raqeem"` with localized `values-ar/strings.xml`, replacing `"RaqeemKmp"`)?
5. **Production `applicationId` & signing:** Is `org.mohtech.app` your final production package name? Do you already have an upload keystore (`.jks`/`.keystore`), is it backed up off-machine, and will you enroll in **Play App Signing**?
6. **Distribution & pricing:** Which countries/regions do you plan to distribute in? Confirm the app will launch as **100% free** with **no ads, no in-app purchases, and no cloud sync**.
7. **Target audience age group:** Which age group will you select in Play Console (recommended: **18 and over**, or **13+** to avoid strict Families Policy obligations unless the app is meant for children)?
8. **Bank SMS feature wording:** Should Bank SMS parsing be **removed** from the Store Listing copy (since no UI or SMS permission exists in the current build), or described only as future/manual copy-paste?
9. **ABI filtering:** Is `arm64-v8a`-only ABI filtering intentional (which drops older 32-bit `armeabi-v7a` devices), or do you want to keep it?
10. **16 KB page-size alignment:** Have you verified (or would you like me to check in Phase 3) that `libonnxruntime.so`, `libsherpa-onnx-*.so`, and `libsqlcipher.so` in the AAB are 16 KB ELF page-size aligned as required by Google Play for apps targeting API 35+?
11. **Language scope for Phase 2 documents:** Confirm whether you want the Privacy Policy in **both English and Arabic** (recommended, since the app UI is Arabic).
