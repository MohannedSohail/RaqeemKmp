# تقرير التدقيق الشامل لمشروع RaqeemKmp (`feature/raqeem-v3-accounting-ledger`)

> **تاريخ التدقيق:** 2026-12-13  
> **النطاق:** قراءة فقط (Read-Only Audit) على الفرع `feature/raqeem-v3-accounting-ledger` مع رصد الفارق بين الملفات المتتبعة (`git ls-files` = 203 ملفات) وحالة شجرة العمل الحالية (52 ملفاً غير متتبع + تعديلات وحذوفات غير مثبّتة للانتقال من `whisper.cpp` + JSON إلى `Sherpa-ONNX` + `SQLDelight/SQLCipher`).  
> **مرجع الحقيقة:** الكود المصدري الفعلي ومخرجات البناء على القرص.

---

## 1. ملخص تنفيذي (Executive Summary)

المشروع في مرحلة **انتقال معماري نشط وغير مكتمل التثبيت (Uncommitted Refactoring)**: انتقل فعلياً في شجرة العمل من `whisper.cpp` (الذي حُذفت ملفات C++/JNI الخاصة به من القرص) ومن ملفات JSON المباشرة إلى محرك **Sherpa-ONNX (FastConformer Arabic INT8)** مع **SQLDelight + SQLCipher (Android) / AES-256-GCM (JVM)**. مع ذلك، ما زالت بقايا البنية القديمة موجودة في الكود (مثل `WhisperPromptBuilder`، `WhisperNativeContextBridge`، أسماء الملفات، وبعض إعدادات CI)، كما توجد فجوات حرجة في سلامة الأرقام المرجعية، وتضارب في تقارير الحصة والديون، ومعالجة ثقيلة على الـ Main Thread.

### أخطر 5 مشاكل مرصودة
1. **[Critical] فقدان استمرارية الأرقام المرجعية وتكرارها بعد إعادة التشغيل (`ReceivablesLedger.kt:65-69`):** العدّادان `settlementSequence = 1000L` و`refNoSequence = 100L` مخزّنان في الذاكرة فقط (`object` properties) ودون حماية تزامن؛ يعودان للقيمة الابتدائية عند كل تشغيل للتطبيق مما ينتج أرقاماً مرجعية مكررة في الدفتر المحاسبي.
2. **[Critical] تقارير المصاريف تستبعد الديون وتخلط العملات وتعرض مبالغ متضاربة (`ExpenseViewModel.kt:158,178`, `XlsxWriter.kt:277,282,298,340-349`, `PdfReportWriter.android.kt:103,172`):** التقارير تُبنى من `personalExpenses` (التي تستبعد `RECEIVABLE`)؛ وعمود "الحصة" في `XlsxWriter` يستخدم `amountPerPerson` لا `effectiveAmount` (`myShare ?: amount`)، بينما يجمع `SUM` المبلغ الكلي المختلط العملات، ويعرض `PdfReportWriter` `item.amount` الكلي في الجدول بينما يعرض `effectiveAmount` في الملخص.
3. **[Critical] خطأ ترجمة (Compile Error) وتغييرات غير مكتملة على iOS (`SherpaOnnxSpeechEngine.swift:19`, `PlatformReportBridge.ios.kt:17-21`):** استخدام `= null` بدلاً من `= nil` في Swift يكسر بناء iOS؛ كما أن `writeExportFileToCache` على iOS تُرجع المسار دون كتابة `bytes` على القرص، ودوال `shareFile`/`saveFile` فارغة (no-op).
4. **[High] I/O وتشغيل خوارزميات ثقيلة على الـ Main Thread وتسريب موارد في ASR (`ExpenseViewModel.kt:5,178,284,371,1028,1069,1121`, `PlatformExpenseStorage.jvm.kt:47`, `PlatformExpenseStorage.ios.kt:97`, `AndroidSherpaTranscriber.kt:63-70,132-143,217-221`):**
   - `ExpenseViewModel` يشغّل تصدير XLSX/PDF، وحفظ الملفات، وVAD، ومعالجة NLP، وبناء التقارير على الـ Main Thread (`Dispatchers` مستورد وغير مستخدم).
   - تخزين JVM وiOS يمرران `ioDispatcher = null`.
   - `AndroidSherpaTranscriber.isModelReady()` يحمّل موديل `125.55 MB` ONNX مسبقاً عند الإقلاع، ولا يُلغي تسجيل `trimCallbacks` في `release()` (تسريب Context).
5. **[High] فجوات أمنية وبنائية في التصدير والنسخ الاحتياطي وCI (`.github/workflows/ci.yml:17,31-34`, `AndroidManifest.xml:9`, `XlsxWriter.kt:226-232,365`):**
   - `ci.yml` ينزّل موديل `ggml-tiny-q5_1.bin` القديم دون تحقق SHA-256 checksum، بينما التطبيق الفعلي يستخدم `sherpa-fastconformer-ar`.
   - `allowBackup="false"` لا يمنع نقل البيانات بين الأجهزة (D2D Transfer) على Android 12+ (`targetSdk = 37`) لغياب `android:dataExtractionRules`.
   - `XlsxWriter` لا يهرّب `currency` في `buildSummarySheet:365` ولا يزيل محارف التحكم غير الصالحة في XML 1.0.

---

### التحقق المسبق من النقاط السبع المذكورة في الطلب
| النقطة المرصودة مسبقاً | نتيجة التحقق الفعلي من الكود | الدليل |
|---|---|---|
| 1. `PlatformExpenseStorage.android.kt` يحذف الملف قبل `renameTo` | **تغيّر في شجرة العمل:** انتقل التخزين إلى `SqlDelightExpenseStorage` + `SQLCipher`. الحذف قبل `renameTo` بقي فقط في `AndroidLegacyJsonSource` و`JvmLegacyJsonSource` (أثناء الترحيل لمرة واحدة)، وفي **`JvmAesGcmFieldCipher.writeKeyAtomically`** حيث يحذف `keyFile` قبل `renameTo`! | `PlatformExpenseStorage.android.kt:25-44,54-83`، `JvmAesGcmCipher.kt:93-98`، `SqlDelightExpenseStorage.kt:26-385` |
| 2. `ReceivablesLedger` عدّادا `refNoSequence` و`settlementSequence` في الذاكرة فقط | **مؤكد 100%:** يتصفّران عند كل إعادة تشغيل إلى `100L` و`1000L` بلا حفظ ولا تزامن. | `ReceivablesLedger.kt:65-69` |
| 3. `ExpenseViewModel` يبني التقارير من `personalExpenses` المستبعدة لـ `RECEIVABLE` | **مؤكد 100%:** `loadInitialData` تفلتر `it.recordType != ExpenseRecordType.RECEIVABLE` وتمررها لـ `ReportBuilder.buildReport` وكذلك `selectReportPeriod` و`exportExcelReport` و`exportPdfReport`. | `ExpenseViewModel.kt:158,178-182,1019,1032,1073` |
| 4. `XlsxWriter` و`PdfReportWriter` يخلطان `amountPerPerson` و`amount` مقابل `myShare` | **مؤكد 100%:** `XlsxWriter` يكتب `amountPerPerson` في عمود "الحصة" ويجمع `amount` الكلي في Col C دون جمع الحصة، بينما `buildSummarySheet` يجمع `effectiveAmount`. و`PdfReportWriter.android.kt` يكتب `item.amount` في الجدول مقابل `effectiveAmount` في الملخص. | `XlsxWriter.kt:277,282,298,302,340-349`، `PdfReportWriter.android.kt:103-104,172` |
| 5. `AndroidManifest.xml`: `allowBackup="true"` دون قواعد استثناء | **تغيّر جزئياً في شجرة العمل:** أصبح `android:allowBackup="false"`، لكن ما زالت `android:dataExtractionRules` مفقودة (مما يسمح بنقل D2D على Android 12+). | `AndroidManifest.xml:9` |
| 6. الموديل في `assets` ويُنسخ إلى `filesDir/models` (نسختان) | **تغيّر في شجرة العمل:** `AndroidSherpaTranscriber` يقرأ `sherpa-fastconformer-ar` مباشرة من `appContext.assets` دون نسخ إلى `filesDir/models` (لا توجد نسختان حالياً). | `AndroidSherpaTranscriber.kt:100-103` |
| 7. `ci.yml` ينزّل الموديل دون checksum | **مؤكد 100%:** ينزّل `ggml-tiny-q5_1.bin` عبر `curl -L` دون SHA-256 checksum، وفوق ذلك هو الموديل القديم غير المستخدم. | `.github/workflows/ci.yml:31-34` |

### تعارضات التوثيق مع الكود الفعلي
| الملف التوثيقي | الادعاء في التوثيق | الحقيقة في الكود |
|---|---|---|
| `PROJECT_COMPLETE_REPORT.md:50-52` | التخزين يعتمد على `kotlinx.serialization` JSON | انتقل بالكامل إلى `SqlDelightExpenseStorage` + `SQLCipher`/`AES-GCM` (`SqlDelightEncryptedStorageTest.kt:30-52`) |
| `PROJECT_COMPLETE_REPORT.md:61-68,97` | يعتمد `whisper.cpp` (`libwhisper.so`) + `ggml-tiny-q5_1.bin` (`32MB`) + AAB `35.3`/`35.7 MB` | `cpp/` محذوف؛ التطبيق يستخدم `sherpa-onnx-2.0.3.aar` + `model.int8.onnx` (`125.55 MB`)؛ AAB الفعلي `112.06 MB` |
| `AUDIT_REPORT.md:34,90,94,105-246` | يناقش `VoiceEngine`/`SpeechRecognizer` و`FontFamily.Default` و`SFSpeechRecognizer` | `VoiceEngine.kt` و`AndroidVoiceEngine.kt` محذوفان (`R1SecurityConfigTest.kt:167-182`)؛ الخط هو `Cairo` (`Typography.kt`)؛ iOS يستخدم `SherpaOnnxSpeechEngine.swift` |
| `docs/PROGRESS.md:20,24,35` | التخزين JSON ذرّي؛ المحلل يجتاز 30 سيناريو؛ AAB `35.7MB` | التخزين SQLDelight/SQLCipher؛ `DialectParserTest.kt` يحوي 45 اختباراً؛ AAB الفعلي `112.06 MB` |
| `docs/WHISPER_ARCHITECTURE_GUIDE.md:71-74` | يوثّق `AndroidLocalSpeechTranscriber` وقاعدة ProGuard لـ `org.mohtech.app.ai.whisper.**` | `R1SecurityConfigTest.kt:74-81` يمنع قاعدة `ai.whisper.**` ويفحص `com.k2fsa.sherpa.onnx.**` |

---

## 2. القصة من A إلى Z: حالة الميزات

| الميزة | الحالة الفعلية | التفاصيل والأدلة |
|---|---|---|
| **1. الإقلاع والتهيئة (Splash & Onboarding)** | **تعمل (مع ملاحظات)** | `SplashScreen.kt` (توقيت فعلي 3.5 ثانية رغم أن التوثيق يذكر 1.6 ثانية) و`OnboardingScreen.kt` (4 صفحات + بطاقة تفاعلية تحسب split لكن لا تعرض نتيجته في `:637-640`). |
| **2. التسجيل الصوتي والتفريغ المحلي (Offline ASR)** | **تعمل على Android / مكسورة البناء على iOS / غير مدعومة على Desktop** | Android: `AudioRecord` (`AndroidWhisper.kt:45-118`) + VAD (`VoiceActivityDetector.kt`) + `AndroidSherpaTranscriber` (`sherpa-fastconformer-ar`). iOS: `SherpaOnnxSpeechEngine.swift:19` فيه خطأ `= null` يمنع الترجمة. JVM: stub يعرض شيت الإدخال اليدوي (`WhisperStubs.jvm.kt`). |
| **3. محلل اللهجات العربية (Arabic Dialect NLP)** | **تعمل** | `LocalDialectExpenseParser.kt` + `ArabicNumberNormalizer.kt` + `BankSmsParser.kt` (يدعم بنوك فلسطين/الراجحي/CIB/SNB، وينقصه `JOD`/`دينار` في `BankSmsParser.kt:12,17`). تداخل وتعارض جزئي بين `TranscriptNormalizer.kt:85` و`ArabicSpeechPostProcessor.kt:77`. |
| **4. شيت المراجعة والتعديل وتقسيم الفواتير** | **تعمل** | `ExpenseReviewSheet.kt` + `ReviewSheetDraftLogic.kt` + `AutoBalancingSplitBar.kt` + `ExpenseSplitSplitter.kt` تقسّم الفواتير بدقة minor units عبر `Money.kt` و`SplitCalculator.kt`. |
| **5. التخزين المشفّر والترحيل من JSON** | **تعمل (مع خلل I/O على JVM/iOS)** | `SqlDelightExpenseStorage.kt` + `RaqeemDatabase.sq` + `LegacyJsonMigrator.kt`. Android يستخدم `SQLCipher` + `AndroidKeystoreCipher`. JVM يستخدم `JvmAesGcmCipher` (يفتقر للذرّية في `writeKeyAtomically:93-98` ويعمل على خيط المستدعي). iOS يفتقر لـ `ioDispatcher`. |
| **6. دفتر الديون والتسويات (Receivables Ledger)** | **جزئية (خلل استمرارية الأرقام)** | `ReceivablesLedger.kt` + `ReceivablesScreen.kt` يدعمان التصفية، السداد الكلي/الجزئي، وإلغاء السداد (`voidSettlement`). لكن `refNoSequence`/`settlementSequence` يتصفّران عند كل تشغيل، و`voidSettlement` يمسح الجدول كاملاً `O(N)`. |
| **7. التقارير والتصدير (Dashboard, XLSX, PDF)** | **جزئية (أخطاء محاسبية وحرمان الديون)** | `ReportModels.kt` يحسب بـ `effectiveAmount`، لكن `ExpenseViewModel.kt:158` يستبعد `RECEIVABLE`، و`XlsxWriter.kt:277,298` يخلط `amountPerPerson` و`amount` ويفشل مع تعدد العملات، و`PdfReportWriter.android.kt:172` يعرض `amount` الكلي ويسقط التغليف. iOS تصديره معطّل (`PlatformReportBridge.ios.kt:17-21`). |
| **8. إيصالات الشراء (Receipt Photos)** | **تعمل (حفظ ومعاينة فقط)** | `PlatformReceiptStorage` يحفظ ويضغط صوراً محلياً مع حماية path-traversal. **لا يوجد OCR** لمطابقة الإيصال بعد (مخطط في المرحلة 2.3). |
| **9. الحماية والخصوصية والالتزام بالعمل أوفلاين** | **جزئية** | `INTERNET` غير موجود نهائياً. `allowBackup="false"` موجود دون `dataExtractionRules`. لا يوجد checksum على موديل Sherpa-ONNX أو في `ci.yml`. |
| **10. تقليل الحركة (Reduce Motion)** | **غير موجودة** | لا توجد قراءة لإعدادات نظام تقليل الحركة في أي مكون حركي (`RollingNumberTicker`, `VoiceRecordButton`, `VoiceProcessingOverlay`, `SplashScreen`). |

---

## 3. جدول لكل ملف في المستودع

### 3.أ الملفات المتتبعة في Git (`git ls-files`: 203 ملفات)

#### البناء، الإعدادات، وCI (14 ملفاً)
| المسار | الوظيفة | أهم الأصناف والدوال | من يستدعيه | المشاكل | القرار |
|---|---|---|---|---|---|
| `.github/workflows/ci.yml` | مسار CI للاختبار وبناء Debug/Desktop | `build-and-test` (`:10-44`) | GitHub Actions | ينزّل موديل `ggml-tiny-q5_1.bin` القديم بلا checksum (`:31-34`)؛ وسوم actions غير مثبتة بـ SHA (`:15,20,26`)؛ يستنسخ submodule محذوف (`:17`) | **إصلاح** |
| `.gitignore` | استثناء مخرجات البناء والموديلات والمفاتيح | أنماط `*.onnx`, `*.bin` (`:25-28`) | Git | لا يستثني `*.aar` (مثل `sherpa-onnx-2.0.3.aar` بحجم 50MB) | **إبقاء** |
| `.gitmodules` | تعريف submodule `whisper.cpp` | `androidApp/src/main/cpp/whisper.cpp` (`:1-3`) | Git / CI | يشير إلى مجلد محذوف من شجرة العمل (`androidApp/src/main/cpp` غير موجود) | **حذف** |
| `build.gradle.kts` | ملف Gradle الجذري للـ plugins | `plugins { ... }` (`:1-11`) | Gradle | لا مشاكل | **إبقاء** |
| `settings.gradle.kts` | إعداد المستودعات والوحدات الفرعية | `pluginManagement`, `dependencyResolutionManagement`, `include` | Gradle | يفتقر إلى `RepositoriesMode.FAIL_ON_PROJECT_REPOS` (`:17-28`) | **إصلاح** |
| `gradle.properties` | خصائص JVM وGradle caching وAndroidX | `org.gradle.jvmargs`, `configuration-cache` | Gradle | لا مشاكل | **إبقاء** |
| `gradle/gradle-daemon-jvm.properties` | تثبيت JDK 21 لـ Gradle Daemon | `toolchainVendor=MICROSOFT`, `toolchainVersion=21` | Gradle Wrapper | لا مشاكل | **إبقاء** |
| `gradle/libs.versions.toml` | فهرس إصدارات الاعتماديات | `[versions]`, `[libraries]`, `[plugins]` | ملفات `build.gradle.kts` | `material3 = "1.12.0-alpha03"` إصدار alpha (`:19`)؛ ينقصه `core-splashscreen` | **إصلاح** |
| `gradle/wrapper/gradle-wrapper.properties` | إعداد Gradle Wrapper `9.8.2` | `distributionUrl` (`:4`) | `gradlew` / `gradlew.bat` | يفتقر إلى `distributionSha256Sum` للتحقق من سلامة Gradle | **إصلاح** |
| `gradle/wrapper/gradle-wrapper.jar` | ثنائي Gradle Wrapper | — | `gradlew` / `gradlew.bat` | — | **إبقاء** |
| `gradlew` | سكربت تشغيل Gradle على Unix | — | المطور / CI | لا مشاكل | **إبقاء** |
| `gradlew.bat` | سكربت تشغيل Gradle على Windows | — | المطور | لا مشاكل | **إبقاء** |
| `androidApp/build.gradle.kts` | إعداد بناء تطبيق Android | `android { ... }`, `dependencies` | Gradle `:androidApp` | يثبّت `core-splashscreen:1.0.1` مباشرة (`:17`)؛ `release` بلا `signingConfig` (`:42-51`) | **إصلاح** |
| `shared/build.gradle.kts` | إعداد وحدات KMP وSQLDelight | `kotlin { ... }`, `sqldelight` (`:87-93`) | `:androidApp`, `:desktopApp`, Xcode | يضمّن `libs/sherpa-onnx-2.0.3.aar` دون checksum (`:44`)؛ `compose.uiTooling` في `androidMain` (`:46`)؛ JVM يستخدم SQLite غير مشفّر (`:66-69`) | **إصلاح** |

#### التوثيق والسكربتات (19 ملفاً)
| المسار | الوظيفة | أهم الأصناف والدوال | من يستدعيه | المشاكل | القرار |
|---|---|---|---|---|---|
| `.specify/memory/constitution.md` | دستور الهندسة (المواد 1–7) | مبادئ Offline، Whisper، TDD، Ledger | المطورون/الوكلاء | يلزم بـ `whisper.cpp` GGML (`:11`) وJSON (`:64-65`) خلافاً للكود | **إصلاح** |
| `AGENTS.md` | مواصفات فريق الوكلاء | أدوار `@ux-designer` إلخ | Antigravity | يذكر JSON (`:94`) و`whisper.cpp` (`:119-120`) | **إصلاح** |
| `AUDIT_REPORT.md` | تدقيق قديم (نوفمبر) | `AndroidVoiceEngine`, `SpeechRecognizer` | أرشيفي | يصف ملفات محذوفة (`:34,105-246`) | **حذف** (أو أرشفة) |
| `MARKETING_AND_STORE_KIT.md` | نصوص المتجر والتسويق | Store listing copy | التسويق | لا مشاكل وظيفية | **إبقاء** |
| `PROJECT_COMPLETE_REPORT.md` | تقرير إنجاز قديم | ملخص المراحل | مرجعي | يعارض الكود في التخزين وWhisper وحجم AAB (`:50-68,95-97`) | **إصلاح** |
| `README.md` | واجهة المشروع وأوامر البناء | Features, Gradle commands | المطورون | يذكر `whisper.cpp` وJSON وحجمين مختلفين لـ AAB (`:17-22,50,70-94,115`) | **إصلاح** |
| `docs/PROGRESS.md` | قائمة التقدم المرحلي | المحاور A, B, C, C4, D | المتابعة | يعارض SQLDelight (`:20`)، عدد اختبارات المحلل (`:24`)، وحجم AAB (`:35`) | **إصلاح** |
| `docs/SPEC_V3_PROMPT.md` | برومبت ترقية v3 الأصلي | مواصفات v3 | أرشيفي | يذكر `allowBackup="true"` (`:222`) الذي أصبح `false` | **إبقاء** |
| `docs/VOICE_EVAL.md` | منهجية تقييم الصوت | 30 جملة عربية | الاختبار اليدوي | يقتصر على `tiny-q5_1` و`base` (`:16-17`) بلا Sherpa-ONNX | **إصلاح** |
| `docs/WHISPER_ARCHITECTURE_GUIDE.md` | دليل بنية Whisper JNI | `AndroidLocalSpeechTranscriber` | مرجعي | يوثّق كوداً محذوفاً وقاعدة ProGuard ممنوعة في `R1SecurityConfigTest:74-81` | **حذف** (أو تحديث شامل) |
| `intent.md` | رؤية المنتج ومؤشرات الأداء | Personas, KPIs | مرجعي | يدّعي دقة >95% وزمن <2.5s غير مقاسين (`:35,70`) | **إصلاح** |
| `plan.md` | خطة التنفيذ المرحلية | Phases 0–6 | مرجعي | أعداد الاختبارات وأحجام AAB قديمة (`:12-17,93,96,111`) | **إبقاء** |
| `review.md` | مراجعة المراحل السابقة | P1–P13, V2.2–V3.0 | مرجعي | تضارب أحجام AAB (`:7,43,65,88`) وذكر `whisper.cpp` (`:16`) | **إصلاح** |
| `spec.md` | المواصفات التقنية (P1–P22) | `WhisperContracts`, `ReceivablesLedger` | مرجعي | يذكر `ggml-tiny` (`:64,114`) بدلاً من `sherpa-fastconformer-ar` | **إصلاح** |
| `scripts/generate_master_soundtrack.py` | توليد مسار صوتي WAV | `create_master_soundtrack` | `render_master_video.js:7` | لا مشاكل | **إبقاء** |
| `scripts/generate_promo_video.py` | مولد فيديو ترويجي قديم | `create_soundtrack` | مستقل | استُبدل بـ `generate_master_soundtrack.py` | **حذف** |
| `scripts/render_master_video.js` | تسجيل HTML إلى MP4 عبر Chrome | `postProcessVideos` | مستقل | مسار Chrome ثابت لـ Windows (`:46`) | **إبقاء** |
| `scripts/render_motion_video.html` | مشهد Canvas دعائي 30fps | `drawBackground`, `drawPhoneMockup` | `render_master_video.js:10` | يستورد خط Cairo من Google Fonts (دعائي فقط) | **إبقاء** |
| `scripts/test_recorder.js` | سكربت تجريبي لتسجيل دائرة | `http.createServer` | مؤقت | نموذج تجريبي متروك | **حذف** |

#### تطبيق Android وDesktop وiOS (35 ملفاً)
| المسار | الوظيفة | أهم الأصناف والدوال | من يستدعيه | المشاكل | القرار |
|---|---|---|---|---|---|
| `androidApp/proguard-rules.pro` | قواعد R8/ProGuard | keep لـ Sherpa وSQLCipher، حذف `android.util.Log` | `androidApp/build.gradle.kts:48` | لا يزيل `println` (`kotlin.io.ConsoleKt`) | **إبقاء** |
| `androidApp/src/main/AndroidManifest.xml` | ملف تعريف التطبيق والصلاحيات | `RECORD_AUDIO`, `VIBRATE`, `MainActivity`, `FileProvider` | نظام Android | `allowBackup="false"` بلا `dataExtractionRules` (`:9`)؛ `Theme.Raqeem` بدل `Starting` (`:14`) | **إصلاح** |
| `androidApp/src/main/cpp/CMakeLists.txt` | بناء CMake لـ `whisper.cpp` | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `androidApp/src/main/cpp/jni.cpp` | جسر JNI لـ `whisper.cpp` | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `androidApp/src/main/cpp/whisper.cpp` | مرجع submodule `whisper.cpp` | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `androidApp/src/main/kotlin/org/mohtech/app/MainActivity.kt` | نقطة دخول Android وCompose | `MainActivity`, `onCreate`, `requestMicPermission`, `shareReportFile` | Android Launcher | لا يستدعي `installSplashScreen()` (`:95`)؛ يبتلع أخطاء `shareReportFile` وSAF بصمت (`:88,157`)؛ `pendingFileToSave` لا يُحفظ في `onSaveInstanceState` | **إصلاح** |
| `androidApp/src/main/res/drawable/ic_launcher_background.xml` | خلفية أيقونة التطبيق | Vector/Shape | `mipmap-anydpi-v26` | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/drawable/ic_launcher_foreground.xml` | مقدمة أيقونة التطبيق | Vector | `mipmap-anydpi-v26` | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/drawable-v24/ic_launcher_foreground.xml` | مقدمة أيقونة API 24+ | Vector | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` | Adaptive icon | `<adaptive-icon>` | `AndroidManifest.xml` | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml` | Adaptive round icon | `<adaptive-icon>` | `AndroidManifest.xml` | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-hdpi/ic_launcher.png` | أيقونة HDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-hdpi/ic_launcher_round.png` | أيقونة دائرية HDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-mdpi/ic_launcher.png` | أيقونة MDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-mdpi/ic_launcher_round.png` | أيقونة دائرية MDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-xhdpi/ic_launcher.png` | أيقونة XHDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-xhdpi/ic_launcher_round.png` | أيقونة دائرية XHDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-xxhdpi/ic_launcher.png` | أيقونة XXHDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-xxhdpi/ic_launcher_round.png` | أيقونة دائرية XXHDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-xxxhdpi/ic_launcher.png` | أيقونة XXXHDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png` | أيقونة دائرية XXXHDPI | PNG | Android | لا مشاكل | **إبقاء** |
| `androidApp/src/main/res/values/strings.xml` | سلاسل Android النصية | `app_name = RaqeemKmp` (`:2`) | `AndroidManifest.xml:11` | الاسم التقني `RaqeemKmp` بدل `"رقيم"` | **إصلاح** |
| `androidApp/src/main/res/values/themes.xml` | ثيمات Android | `Theme.Raqeem`, `Theme.Raqeem.Starting` | `AndroidManifest.xml:14` | `Theme.Raqeem.Starting` (`:12-16`) غير مستخدم | **إصلاح** |
| `androidApp/src/main/res/xml/file_paths.xml` | مسارات `FileProvider` | `reports/`, `receipts/` (`:3-4`) | `AndroidManifest.xml:33` | لا مشاكل (مقيّد جيداً) | **إبقاء** |
| `desktopApp/build.gradle.kts` | إعداد بناء تطبيق Desktop | `compose.desktop`, `mainClass` | Gradle `:desktopApp` | `packageName = "org.mohtech.app"` (`:24`) بدل `"Raqeem"` | **إصلاح** |
| `desktopApp/src/main/kotlin/org/mohtech/app/main.kt` | نقطة دخول Desktop | `main()`, `App()` | `:desktopApp` | عنوان النافذة `"RaqeemKmp"` (`:9`) | **إصلاح** |
| `iosApp/Configuration/Config.xcconfig` | إعدادات Xcode | `TEAM_ID`, `PRODUCT_BUNDLE_IDENTIFIER` | `project.pbxproj` | `$(TEAM_ID)` ملصق بـ `PRODUCT_BUNDLE_IDENTIFIER` (`:4`) | **إصلاح** |
| `iosApp/iosApp.xcodeproj/project.pbxproj` | مشروع Xcode | `Compile Kotlin Framework` | Xcode | `IPHONEOS_DEPLOYMENT_TARGET = 18.2` مرتفع جداً (`:224,283`) | **إصلاح** |
| `iosApp/iosApp.xcodeproj/project.xcworkspace/contents.xcworkspacedata` | ملف workspace لـ Xcode | — | Xcode | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/Assets.xcassets/AccentColor.colorset/Contents.json` | لون التمييز لـ iOS | JSON | Xcode | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/Contents.json` | توصيف أيقونة iOS | JSON | Xcode | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png` | أيقونة App Store 1024 | PNG | Xcode | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/Assets.xcassets/Contents.json` | فهرس Assets | JSON | Xcode | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/Preview Content/Preview Assets.xcassets/Contents.json` | أصول معاينة SwiftUI | JSON | Xcode | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/ContentView.swift` | غلاف SwiftUI لـ Compose | `ComposeView`, `ContentView` | `iOSApp.swift:12` | لا مشاكل | **إبقاء** |
| `iosApp/iosApp/Info.plist` | خصائص تطبيق iOS | `NSMicrophoneUsageDescription` | iOS runtime | ينقصه `ITSAppUsesNonExemptEncryption` و`NSPhotoLibraryUsageDescription` | **إبقاء** |
| `iosApp/iosApp/iOSApp.swift` | نقطة دخول iOS `@main` | `iOSApp.init()` (`:6-8`) | iOS OS | يعتمد على `SherpaOnnxSpeechEngine` المكسور ترجمته | **إبقاء** |

#### الكود المشترك `shared/src/commonMain` (62 ملفاً)
| المسار | الوظيفة | أهم الأصناف والدوال | من يستدعيه | المشاكل | القرار |
|---|---|---|---|---|---|
| `shared/src/commonMain/composeResources/drawable/compose-multiplatform.xml` | شعار قالب KMP | Vector | غير مستخدم | بقايا القالب | **حذف** |
| `shared/src/commonMain/composeResources/font/cairo.ttf` | خط Cairo العربي | TTF (`580 KB`) | `Typography.kt` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/App.kt` | الجذر العام والربط والتنقل | `App`, `AppDestination` | منصات الدخول | لا مشاكل حرجة | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/AppNavigationState.kt` | حالة التنقل + `Saver` | `AppNavigationState` | `App.kt:52` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/Greeting.kt` | ترحيب قالب KMP | `Greeting` | لا أحد | كود ميت من القالب | **حذف** |
| `shared/src/commonMain/kotlin/org/mohtech/app/GreetingUtil.kt` | أداة قالب KMP | `sayHello` | `Greeting.kt:7` | كود ميت من القالب | **حذف** |
| `shared/src/commonMain/kotlin/org/mohtech/app/Platform.kt` | واجهة قالب KMP | `Platform`, `getPlatform` | `Greeting.kt` فقط | كود ميت من القالب | **حذف** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/audio/AudioProcessing.kt` | معالجة صوت PCM 16kHz | `AudioProcessor` (`applyHighPassFilter`, `calculateRmsAmplitude`) | `VoiceActivityDetector`, `ExpenseViewModel`, `AndroidSherpaTranscriber` | تعليقات قديمة تذكر `Whisper.cpp` (`:19,157`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/audio/VoiceActivityDetector.kt` | كشف النشاط الصوتي (VAD) | `VoiceActivityDetector`, `VadResult` | `ExpenseViewModel.kt:284,332` | خاصية `maxSilenceFrames` غير مستخدمة (`:33,39`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/audio/VoiceEngine.kt` | محرك الصوت القديم | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/whisper/WhisperContracts.kt` | عقود ASR والميكروفون | `LocalSpeechTranscriber`, `RawAudioRecorder`, `WhisperNativeContextBridge` | `App.kt`, `ExpenseViewModel` | `WhisperNativeContextBridge` (`:64-87`) كود ميت من `whisper.cpp`؛ إعدادات `ggml-small` لا تنطبق على Sherpa (`:18-25`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/nlp/ArabicNumberNormalizer.kt` | تحويل الأرقام والكلمات العربية | `ArabicNumberNormalizer` | `LocalDialectExpenseParser`, `BankSmsParser`, `ReviewSheetDraftLogic` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/nlp/BankSmsParser.kt` | تحليل رسائل البنوك القصيرة | `BankSmsParser.parse` | `LocalDialectExpenseParser.kt:57` | يفتقد دعم `JOD`/`دينار` (`:12,17`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/nlp/LocalDialectExpenseParser.kt` | محلل اللهجات العربية وتقسيم الفواتير | `LocalDialectExpenseParser` (`parseSpokenText`) | `ExpenseViewModel`, `ExpenseReviewSheet`, `OnboardingScreen` | `idCounter` غير متزامن (`:21-22`)؛ قاعدة حرف `ل` قد تحرّف أسماء مثل `لؤي` (`:176`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/ai/nlp/TranscriptNormalizer.kt` | تطبيع النص الصوتي بالـ Levenshtein | `TranscriptNormalizer.normalize` | `ExpenseViewModel`, `ExpenseReviewSheet` | يتداخل ويتعارض مع `ArabicSpeechPostProcessor` (`"توكسي"->"تاكسي"` في `:85` مقابل `"تاكسي"->"تكسي"`) | **دمج** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/haptics/RaqeemHaptics.kt` | واجهة الاهتزازات التفاعلية | `RaqeemHaptics`, `HapticKind` | `Theme.kt`, `MainShell.kt` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/theme/Color.kt` | ألوان Slate & Emerald | `RaqeemColors` | كل الواجهات | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/theme/Theme.kt` | ثيم التطبيق وفرض RTL | `RaqeemTheme` | `App.kt:77` | معامل `darkTheme` غير مستخدم (`:32`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/theme/Typography.kt` | سلم الخطوط مع Cairo | `createRaqeemTypography` | `Theme.kt:36-37` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/ui/AmountFormatter.kt` | تنسيق المبالغ والكسور العشرية | `formatCurrencyAmount` | البطاقات والرسوم والتقارير | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/ui/BackHandler.kt` | معالجة زر الرجوع (`expect`) | `BackHandler` | `MainShell`, `ReceivablesScreen` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/ui/RaqeemIcons.kt` | أيقونات مرسومة بـ Canvas | `RaqeemIcons` | كل الواجهات | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/ui/RaqeemSnackbarHost.kt` | شريط التنبيهات مع عداد Undo | `RaqeemSnackbarHost` | `MainShell.kt:800` | `fillMaxWidth(fraction = progressAnim.value)` يعيد القياس كل إطار (`:196`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/core/ui/RollingNumberTicker.kt` | عداد أرقام متحرك | `RollingNumberTicker` | `BudgetRadarCard`, `HomeTab`, `ReportsTab`, `ReceivablesScreen` | لا يدعم تقليل الحركة | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/accounting/ExpenseSplitSplitter.kt` | تقسيم الفاتورة إلى شخصي + ذمم | `ExpenseSplitSplitter.splitItem` | `ExpenseViewModel.kt:756` | يستدعي `ReceivablesLedger.nextRefNo()` المعطّل؛ تسلسل غير متزامن (`:18-19`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/accounting/Money.kt` | حسابات مالية دقيقة بالـ minor units | `Money` (`doubleToMinor`, `distributeSplitEvenly`) | المحاسبة والتخزين | لا يفحص `NaN`/`Infinity` داخل `doubleToMinor` (`:72-80`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/accounting/ReceivablesLedger.kt` | دفتر الديون والمدقق المحاسبي | `ReceivablesLedger`, `LedgerIntegrityChecker` | `ExpenseViewModel`, `XlsxWriter` | **Critical:** `refNoSequence` و`settlementSequence` في الذاكرة فقط (`:65-69`)؛ `verify` يتخطى `PAYABLE` (`:455`)؛ `renameParty` يطابق بالاسم فقط | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/accounting/SplitCalculator.kt` | حاسبة التقسيم التلقائي | `SplitCalculator` | شيت المراجعة | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/model/ExpenseModels.kt` | نماذج البيانات القابلة للتسلسل | `ExpenseItem`, `ExpenseSplit`, `Allocation`, `Settlement` | كل المشروع | `Transient` مستورد وغير مستخدم (`:4`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/repository/CalendarWeekUtil.kt` | حدود اليوم والأسبوع | `CalendarWeekUtil` | `ExpenseRepository.kt:93,106` | استيراد `Clock` غير مستخدم (`:3`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/repository/ExpenseRepository.kt` | مستودع المصاريف بـ `StateFlow` | `LocalExpenseRepository` | `App.kt:60`, `ExpenseViewModel` | يحمل كل الصفوف بالذاكرة؛ لا يستخدم استعلامات SQL للجمع؛ `exportCsv` لا يحمي من formula injection (`:132-163`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/storage/AppPreferences.kt` | عقد الإعدادات (`expect`) | `AppPreferences` | `App`, `ExpenseRepository`, `ExpenseViewModel` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/data/storage/PlatformExpenseStorage.kt` | عقد التخزين (`expect`) | `PlatformExpenseStorage` | `App.kt`, `ExpenseRepository` | تعليق قديم يذكر JSON (`:7`)؛ يخفي دوال `SqlDelightExpenseStorage` | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ExpenseContract.kt` | عقد MVI للوحة التحكم | `ExpenseUiState`, `ExpenseIntent`, `ExpenseEffect` | `ExpenseViewModel`, `MainShell` | حقول/نوايا ميتة (`showBudgetEditor:90`, `ShareReportFile:188`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ExpenseViewModel.kt` | منطق الحالة والصوت والتقارير | `ExpenseViewModel` | `App.kt:64` | يستبعد `RECEIVABLE` من التقارير (`:158`)؛ عمل ثقيل على Main Thread (`:178,284,371,1028,1069,1121`)؛ يدعو `WhisperPromptBuilder` غير المستخدم (`:320`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/AutoBalancingSplitBar.kt` | شريط توزيع الحصص RTL | `AutoBalancingSplitBar` | `ExpenseReviewSheet.kt:1038` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/BudgetEditorDialog.kt` | حوار تعديل الميزانية | `BudgetEditorDialog` | `MainShell.kt:310` | يقبل نقطتين عشريتين ولا يدعم أرقاماً عربية هندية (`:132`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/BudgetRadarCard.kt` | بطاقة الميزانية والرادار | `BudgetRadarCard` | `HomeTab.kt:73` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ConfirmActionDialog.kt` | حوار تأكيد الحذف/التكرار | `ConfirmActionDialog` | `MainShell.kt:297` | يعرض `item.amount` بدل `effectiveAmount` (`:277`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/DashboardScreen.kt` | غلاف `MainShell` | `DashboardScreen` | `App.kt:127` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ExpenseHistoryList.kt` | مكون تاريخ قديم | `ExpenseHistorySection` | **لا أحد (0 مستدعين)** | كود ميت؛ يستخدم `amountPerPerson` (`:337`) | **حذف** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ExpenseItemCard.kt` | بطاقة البند القابلة للسحب | `ExpenseItemCard` | `HomeTab`, `HistoryTab` | `Modifier.scale` في الـ composition (`:143`)؛ يعرض `item.amount` (`:278`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ExpenseReviewSheet.kt` | شيت مراجعة البنود وتقسيمها | `ExpenseReviewSheet`, `ReviewItemCard` | `MainShell.kt:252` | خفيف مع ملاحظة تشغيل اقتراحات التصحيح على Main | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/MainShell.kt` | الهيكل الرئيسي ذو 4 تبويبات | `MainShell`, `RaqeemBottomNavBar` | `DashboardScreen.kt:17` | حالة `showBudgetEditor` محلية بدل state (`:113`)؛ `Modifier.offset` في layout phase (`:507`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/PoliteFallbackSheet.kt` | شيت الإدخال اليدوي البديل | `PoliteFallbackSheet` | `MainShell.kt:280` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ReceiptPreviewDialog.kt` | معاينة صورة الإيصال | `ReceiptThumbnailBox`, `ReceiptPreviewDialog` | `MainShell`, `ExpenseReviewSheet`, `ReceivablesScreen` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ReviewSheetDraftLogic.kt` | منطق مسودة المراجعة والتقسيم | `ExpenseItemDraft`, `buildConfirmedBatch` | `ExpenseReviewSheet`, الاختبارات | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/VoiceProcessingOverlay.kt` | شاشة معالجة الصوت (3 مراحل) | `VoiceProcessingOverlay` | `MainShell.kt:237` | تخصيص `Brush` كل إطار (`:162,567`)؛ تحريك `.height()` و`pulseGlow` في layout/composition (`:359,442`)؛ لا يدعم تقليل الحركة | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/VoiceRecordButton.kt` | زر التسجيل الصوتي الهيدروليكي | `VoiceRecordButton` | `MainShell.kt:778` | لا يدعم تقليل الحركة | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/WeeklySpendingChart.kt` | رسم بياني أسبوعي RTL تفاعلي | `WeeklySpendingChart` | `ReportsTab.kt:194` | `Modifier.height(animatedHeight)` في layout phase (`:399`)؛ معامل `onBarTap` غير مستخدم (`:191`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/receivables/ReceivablesScreen.kt` | شاشة إدارة الديون والسداد | `ReceivablesScreen`, `PartyDetailView` | `MainShell.kt:323` | `activeCurrency` غير مستخدم (`:388`)؛ `SettleAllDialog` يطلق N نوايا منفصلة في حلقة (`:291`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/tabs/HistoryTab.kt` | تبويب السجل والبحث | `HistoryTab` | `MainShell.kt:700` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/tabs/HomeTab.kt` | التبويب الرئيسي | `HomeTab`, `ReceivablesSummaryCard` | `MainShell.kt:675` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/tabs/ReportsTab.kt` | تبويب التقارير والتصدير | `ReportsTab` | `MainShell.kt:724` | ينشئ `PdfReportWriter()` داخل `remember` (`:78`) | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/tabs/SettingsTab.kt` | تبويب الإعدادات والخصوصية | `SettingsTab` | `MainShell.kt:747` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/onboarding/OnboardingScreen.kt` | شاشة الترحيب (4 صفحات) | `OnboardingScreen` | `App.kt:111` | `pages` يعاد بناؤها كل recomposition (`:101`)؛ يحسب `batch`/`item` ويتجاهلها (`:637-640`)؛ نص يذكر JSON (`:835`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.kt` | عقد تخزين الإيصالات (`expect`) | `PlatformReceiptStorage`, `sanitizeReceiptKey` | `ExpenseReviewSheet`, `ReceiptPreviewDialog` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/receipts/ReceiptImagePicker.kt` | واجهة اختيار صورة الإيصال | `ReceiptPickerBridge`, `PlatformReceiptPicker` | `ExpenseReviewSheet.kt:626`, `MainActivity` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/reports/ExportNamer.kt` | مولّد أسماء ملفات التصدير | `ExportNamer` | `ExpenseViewModel` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/reports/PdfReportWriter.kt` | عقد كتابة PDF (`expect`) | `PdfReportWriter` | `ExpenseViewModel`, `ReportsTab` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/reports/PlatformReportBridge.kt` | عقد مشاركة/حفظ الملفات (`expect`) | `PlatformReportBridge`, `writeExportFileToCache` | `ExpenseViewModel`, `MainShell` | التعليق يذكر 24 ساعة مقابل 7 أيام فعلياً (`:13`) | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/reports/ReportModels.kt` | نماذج وبناء التقارير وكشوف الحساب | `ReportBuilder`, `AccountingReportUtil` | `ExpenseViewModel`, `XlsxWriter`, `ReceivablesScreen` | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/reports/XlsxWriter.kt` | مولّد XLSX بـ Pure Kotlin ZIP/XML | `XlsxWriter`, `PureZipBuilder`, `PureCrc32` | `ExpenseViewModel.kt:1036,1125` | عمود الحصة يستخدم `amountPerPerson` (`:277`)؛ `SUM` مختلط العملات (`:298,632,881`)؛ `currency` بلا `escapeXml` (`:365`)؛ لا يزيل محارف التحكم XML 1.0 | **إصلاح** |
| `shared/src/commonMain/kotlin/org/mohtech/app/feature/splash/SplashScreen.kt` | شاشة البداية المتحركة | `SplashScreen`, `AcousticWaveformBars` | `App.kt:104` | `floatOffsetY` غير مستخدم (`:138-146`)؛ التوقيت `3500L` بدل `1.6s` (`:67`)؛ تحريك في composition/layout؛ بلا تقليل حركة | **إصلاح** |

#### تطبيقات المنصات `androidMain` و`jvmMain` و`iosMain` (32 ملفاً)
| المسار | الوظيفة | أهم الأصناف والدوال | من يستدعيه | المشاكل | القرار |
|---|---|---|---|---|---|
| `shared/src/androidMain/kotlin/org/mohtech/app/Platform.android.kt` | تنفيذ `Platform` على Android | `AndroidPlatform` | `Platform.kt` | مرتبط بكود القالب الميت | **حذف** |
| `shared/src/androidMain/kotlin/org/mohtech/app/ai/audio/AndroidVoiceEngine.kt` | محرك الصوت القديم | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `shared/src/androidMain/kotlin/org/mohtech/app/ai/whisper/AndroidWhisper.kt` | مسجل `AudioRecord` + مصنع Sherpa | `AndroidRawAudioRecorder`, `createLocalSpeechTranscriber` | `App.kt:61-62` | اسم الملف مضلّل؛ خطأ `record.read` يترك الميكروفون محجوزاً (`:107-118`) | **إصلاح** |
| `shared/src/androidMain/kotlin/org/mohtech/app/core/haptics/AndroidRaqeemHaptics.kt` | اهتزازات Android `Vibrator` | `AndroidRaqeemHaptics` | `Theme.kt` | لا مشاكل | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/core/ui/BackHandler.android.kt` | `BackHandler` لـ Android | `BackHandler` | `MainShell`, `ReceivablesScreen` | لا مشاكل | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/data/storage/AndroidContextHolder.kt` | مرجع `applicationContext` | `AndroidContextHolder.context` | `MainActivity`, مصانع Android | `context` غير موسوم بـ `@Volatile` (`:6`) | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/data/storage/AppPreferences.android.kt` | تفضيلات `SharedPreferences` | `AndroidAppPreferences` | `App.kt` | لا مشاكل حرجة | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/data/storage/PlatformExpenseStorage.android.kt` | تخزين Android بـ SQLCipher + Keystore | `AndroidPlatformExpenseStorage`, `AndroidLegacyJsonSource` | `App.kt:59` | حذف قبل `renameTo` في الترحيل فقط (`:25-44`) | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.android.kt` | ضغط وحفظ صور الإيصالات على Android | `PlatformReceiptStorage` | `ExpenseReviewSheet`, `ReceiptPreviewDialog` | لا مشاكل | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/feature/reports/AndroidReportBridge.kt` | حامل دوال المشاركة والحفظ لـ Android | `AndroidReportBridge` | `MainActivity`, `PlatformReportBridge.android.kt` | لا مشاكل | **إبقاء** |
| `shared/src/androidMain/kotlin/org/mohtech/app/feature/reports/PdfReportWriter.android.kt` | كاتب PDF بـ `PdfDocument` وRTL | `PdfReportWriter` | `ExpenseViewModel`, `ReportsTab` | يكتب `item.amount` بدل `effectiveAmount` (`:172`)؛ ارتفاع صف ثابت `18f` (`:185`) يسبب تداخل الأسطر؛ `document.close()` خارج `try/finally` (`:194`) | **إصلاح** |
| `shared/src/androidMain/kotlin/org/mohtech/app/feature/reports/PlatformReportBridge.android.kt` | جسر تصدير التقارير على Android | `PlatformReportBridge`, `writeExportFileToCache` | `ExpenseViewModel` | تنظيف الكاش كل 7 أيام لا فور انتهاء المشاركة (`:24-35`) | **إبقاء** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/Platform.jvm.kt` | تنفيذ `Platform` على JVM | `JVMPlatform` | `Platform.kt` | كود قالب ميت | **حذف** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/ai/audio/VoiceEngine.jvm.kt` | محرك الصوت القديم JVM | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/ai/whisper/WhisperStubs.jvm.kt` | بديل صوتي لـ Desktop | `JvmLocalSpeechTranscriber`, `JvmRawAudioRecorder` | `App.kt` | لا مشاكل | **إبقاء** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/core/haptics/JvmRaqeemHaptics.kt` | `NoOpRaqeemHaptics` لـ JVM | `createRaqeemHaptics` | `Theme.kt` | لا مشاكل | **إبقاء** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/core/ui/BackHandler.jvm.kt` | `BackHandler` فارغ لـ JVM | `BackHandler` | `MainShell` | لا مشاكل | **إبقاء** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/data/storage/AppPreferences.jvm.kt` | تفضيلات `config.properties` | `JvmAppPreferences` | `App.kt` | `save()` يكتب مباشرة دون `.tmp` ذرّي ولا تزامن (`:56-58`) | **إصلاح** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/data/storage/PlatformExpenseStorage.jvm.kt` | تخزين JVM بـ SQLite + AES-GCM | `JvmPlatformExpenseStorage` | `App.kt`, الاختبارات | `ioDispatcher = null` (`:47,110`) يسبّب I/O على الـ Main Thread؛ اسم ملف قديم `expenses.json` | **إصلاح** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.jvm.kt` | تخزين الإيصالات على JVM | `PlatformReceiptStorage` | `ExpenseReviewSheet` | لا مشاكل | **إبقاء** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/feature/reports/PdfReportWriter.jvm.kt` | Stub لـ PDF على JVM | `PdfReportWriter` | `ExpenseViewModel` | لا مشاكل | **إبقاء** |
| `shared/src/jvmMain/kotlin/org/mohtech/app/feature/reports/PlatformReportBridge.jvm.kt` | جسر التقارير على JVM | `PlatformReportBridge` | `ExpenseViewModel` | `shareFile`/`saveFile` فارغة | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/MainViewController.kt` | نقطة دخول UI لـ iOS | `MainViewController` | `ContentView.swift` | لا مشاكل | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/Platform.ios.kt` | تنفيذ `Platform` على iOS | `IOSPlatform` | `Platform.kt` | كود قالب ميت | **حذف** |
| `shared/src/iosMain/kotlin/org/mohtech/app/ai/audio/VoiceEngine.ios.kt` | محرك الصوت القديم iOS | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `shared/src/iosMain/kotlin/org/mohtech/app/ai/whisper/WhisperStubs.ios.kt` | جسر الصوت لـ Swift `SherpaOnnx` | `IosSpeechBridgeHolder`, `IosLocalSpeechTranscriber` | `App.kt`, `iOSApp.swift` | ينفّذ `ArabicSpeechPostProcessor.clean` مرتين مع ViewModel (`:37`) | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/core/haptics/IosRaqeemHaptics.kt` | `NoOpRaqeemHaptics` لـ iOS | `createRaqeemHaptics` | `Theme.kt` | لا مشاكل | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/core/ui/BackHandler.ios.kt` | `BackHandler` فارغ لـ iOS | `BackHandler` | `MainShell` | لا مشاكل | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/data/storage/AppPreferences.ios.kt` | تفضيلات `NSUserDefaults` | `IosAppPreferences` | `App.kt` | لا مشاكل | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/data/storage/PlatformExpenseStorage.ios.kt` | تخزين iOS بـ `NativeSqliteDriver` | `IosPlatformExpenseStorage` | `App.kt` | لا يمرر `ioDispatcher` (`:97-101`)؛ يتجاهل خطأ `setAttributes` (`:139`) | **إصلاح** |
| `shared/src/iosMain/kotlin/org/mohtech/app/feature/receipts/PlatformReceiptStorage.ios.kt` | تخزين الإيصالات على iOS | `PlatformReceiptStorage` | `ExpenseReviewSheet` | `activePickerDelegate` متغير مفرد (`:60`) | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/feature/reports/PdfReportWriter.ios.kt` | Stub لـ PDF على iOS | `PdfReportWriter` | `ExpenseViewModel` | لا مشاكل | **إبقاء** |
| `shared/src/iosMain/kotlin/org/mohtech/app/feature/reports/PlatformReportBridge.ios.kt` | جسر التقارير على iOS | `PlatformReportBridge` | `ExpenseViewModel` | **خلل:** `writeExportFileToCache` لا تكتب `bytes` على القرص (`:17-21`)؛ `shareFile`/`saveFile` معطّلتان (`:7-14`) | **إصلاح** |

#### الاختبارات المتتبعة `commonTest` و`jvmTest` (41 ملفاً)
| المسار | الوظيفة | أهم الأصناف والدوال | النطاق | المشاكل | القرار |
|---|---|---|---|---|---|
| `shared/src/commonTest/kotlin/org/mohtech/app/ai/audio/AudioProcessingTest.kt` | اختبارات DSP وHPF والـ RMS | `AudioProcessingTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/ai/audio/VoiceActivityDetectorTest.kt` | اختبارات VAD وتقسيم الصمت | `VoiceActivityDetectorTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/ai/nlp/DialectParserTest.kt` | 45 اختباراً لتحليل اللهجات والأرقام | `DialectParserTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/ai/nlp/TranscriptNormalizerTest.kt` | 20 حالة لاختبار `TranscriptNormalizer` | `TranscriptNormalizerTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/ai/whisper/FakeTranscriberTest.kt` | اختبارات بدائل النسخ والتسجيل | `FakeTranscriberTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/ai/whisper/FakeWhisperDoubles.kt` | بدائل اختبار `FakeTranscriber` | `FakeTranscriber`, `FakeAudioRecorder` | `commonTest` | يذكر `ggml-tiny.bin` (`:24`) | **إصلاح** |
| `shared/src/commonTest/kotlin/org/mohtech/app/core/ui/AmountFormatterTest.kt` | اختبارات تنسيق العملات | `AmountFormatterTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/data/StorageSerializationTest.kt` | اختبارات JSON والترحيل من v2 | `StorageSerializationTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/data/accounting/ReceivablesLedgerTest.kt` | اختبارات `Money` و`ReceivablesLedger` | `ReceivablesLedgerTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/data/repository/CalendarWeekUtilTest.kt` | اختبارات حدود الأسبوع | `CalendarWeekUtilTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/data/repository/ExpenseRepositoryTest.kt` | اختبارات CRUD وCSV/JSON | `ExpenseRepositoryTest` | `commonTest` | يكرر fakes التخزين | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/e2e/Phase3WorkflowE2eTest.kt` | اختبارات E2E الشاملة (2087 سطراً) | `Phase3WorkflowE2eTest` | `commonTest` | ملف ضخم ويكرر fakes | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/dashboard/ExpenseViewModelTest.kt` | اختبارات MVI `ExpenseViewModel` | `ExpenseViewModelTest` | `commonTest` | يكرر fakes | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/dashboard/Phase3M1Test.kt` | اختبارات تعديل النص وتقسيم الفواتير | `Phase3M1Test` | `commonTest` | يكرر fakes | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/dashboard/Phase3M3UiLogicTest.kt` | اختبارات مسودة المراجعة والإيصالات | `Phase3M3UiLogicTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/dashboard/VoicePipelineFallbackTest.kt` | اختبارات السقوط الآمن للإدخال اليدوي | `VoicePipelineFallbackTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/dashboard/ui/Phase3M4UiLogicTest.kt` | اختبارات منطق الحركات والرسوم | `Phase3M4UiLogicTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/dashboard/ui/WeeklySpendingChartTest.kt` | اختبارات الرسم الأسبوعي والسحب RTL | `WeeklySpendingChartTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/reports/AccountingReportsTest.kt` | اختبارات كشوف الحساب والتقادم | `AccountingReportsTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/reports/ExportNamerTest.kt` | اختبارات تسمية ملفات التصدير | `ExportNamerTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/feature/reports/ReportBuilderTest.kt` | اختبارات تصفية وتجميع التقارير | `ReportBuilderTest` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/sanitization/SanitizationInspector.kt` | عقد فحص الكود المصدري (`expect`) | `ProjectSourceInspector` | `commonTest` | لا مشاكل | **إبقاء** |
| `shared/src/commonTest/kotlin/org/mohtech/app/sanitization/SanitizationTest.kt` | فحص عدم وجود `INTERNET` و`android.speech` | `SanitizationTest` | `commonTest` | يتداخل مع `SanitizationRequirementsTest` | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/ai/whisper/WhisperContextLifecycleTest.kt` | اختبار دورة حياة `whisper.cpp` | — | **محذوف في شجرة العمل** | محذوف فعلياً وبقي في Git index | **حذف** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/ai/whisper/WhisperContractsSpecificationTest.kt` | اختبارات عقود `WhisperContracts` | `WhisperContractsSpecificationTest` | `jvmTest` | يفترض `ggml-small-q5_1.bin` (`:24`) | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/e2e/Phase3PlatformAndAuditE2eTest.kt` | اختبارات المنصة والملفات (1546 سطراً) | `Phase3PlatformAndAuditE2eTest` | `jvmTest` | يعتمد على regex هش على النصوص (`:194-238`) | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/feature/dashboard/ProcessingStageTest.kt` | اختبارات مراحل المعالجة | `ProcessingStageTest` | `jvmTest` | يكرر fakes | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/feature/onboarding/AppNavigationStateTest.kt` | اختبارات `AppNavigationState` | `AppNavigationStateTest` | `jvmTest` | يتداخل مع `SplashOnboardingStateMachineTest` | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/feature/onboarding/SplashOnboardingStateMachineTest.kt` | اختبارات آلة حالة البداية | `SplashOnboardingStateMachineTest` | `jvmTest` | يتداخل مع `AppNavigationStateTest` | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/feature/receipts/Phase3ReceiptStorageTest.kt` | اختبارات ضغط وحفظ الإيصالات | `Phase3ReceiptStorageTest` | `jvmTest` | لا مشاكل | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/feature/reports/XlsxWriterTest.kt` | اختبارات توليد ملفات XLSX | `XlsxWriterTest` | `jvmTest` | لا يختبر تضارب `effectiveAmount` وتعدد العملات | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/integration/CrossFeatureIntegrationTest.kt` | اختبارات تكامل R1–R7 | `CrossFeatureIntegrationTest` | `jvmTest` | يفترض `ggml-small-q5_1.bin` (`:93`) | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/sanitization/Phase3M4DesignComplianceTest.kt` | فحص الالتزام بالتصميم وCairo وRTL | `Phase3M4DesignComplianceTest` | `jvmTest` | لا مشاكل | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/sanitization/SanitizationInspector.jvm.kt` | تنفيذ فحص الملفات المصدرية | `ProjectSourceInspector` | `jvmTest` | لا مشاكل | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/sanitization/SanitizationRequirementsTest.kt` | فحص الأوفلاين والروابط المسموحة | `SanitizationRequirementsTest` | `jvmTest` | يتداخل مع `SanitizationTest` | **إبقاء** |
| `shared/src/jvmTest/kotlin/org/mohtech/app/scenario/RealWorldScenarioTest.kt` | اختبارات سيناريوهات واقعية S1–S5 | `RealWorldScenarioTest` | `jvmTest` | يكرر fakes | **إبقاء** |

---

### 3.ب الملفات غير المتتبعة في شجرة العمل (`git ls-files --others`: 52 ملفاً)
| المسار | الوظيفة | المشاكل / الملاحظات | القرار |
|---|---|---|---|
| `androidApp/src/main/assets/sherpa-fastconformer-ar/model.int8.onnx` (غير متتبع/مستثنى) و`tokens.txt` | موديل Sherpa-ONNX العربي (`125.55 MB` + `12.9 KB`) | لا يوجد تحقق SHA-256 عند التحميل؛ حجم ضخم داخل APK | **إبقاء** |
| `androidApp/src/main/res/drawable/ic_launcher_mark.png` | شعار للأيقونة | — | **إبقاء** |
| `shared/libs/sherpa-onnx-2.0.3.aar` | مكتبة Sherpa-ONNX (`49.98 MB`) | ملف ثنائي بدون تحقق SHA-256 | **إبقاء** |
| `iosApp/iosApp/SherpaOnnxSpeechEngine.swift` | محرك Sherpa-ONNX و`AVAudioEngine` لـ iOS | **خطأ ترجمة** (`= null` في `:19`)؛ بلا lock أو preprocessing | **إصلاح** |
| `shared/src/androidMain/.../ai/audio/VoicePlaybackController.android.kt` | تشغيل الصوت المؤقت بـ `AudioTrack` | شرط `deleteTempFiles` زائد (`:234`) | **إبقاء** |
| `shared/src/commonMain/.../ai/audio/VoicePlaybackController.kt` + `.ios.kt` + `.jvm.kt` | واجهة وstubs تشغيل الصوت | لا مشاكل | **إبقاء** |
| `shared/src/androidMain/.../ai/whisper/AndroidSherpaTranscriber.kt` | تفريغ الصوت بـ Sherpa-ONNX | تسريب `trimCallbacks` (`:63,217`)؛ تحميل مسبق في `isModelReady` (`:132`)؛ tag قديم (`:199`) | **إصلاح** |
| `shared/src/commonMain/.../ai/whisper/WhisperPromptBuilder.kt` | بناء prompt لـ Whisper | غير مستخدم فعلياً مع FastConformer CTC | **حذف** |
| `shared/src/commonMain/.../ai/nlp/ArabicSpeechPostProcessor.kt` | تنظيف مخرجات ASR وتصحيح الأسماء | يتكرر تشغيله مرتين ويتعارض مع `TranscriptNormalizer` | **دمج** |
| `shared/src/commonMain/.../core/ui/TimeFormatter.kt` | تنسيق الوقت العربي 12 ساعة | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/.../data/storage/FieldCipher.kt` | واجهة تشفير الحقول + `NoOpFieldCipher` | لا مشاكل | **إبقاء** |
| `shared/src/androidMain/.../data/storage/AndroidKeystoreCipher.kt` | إدارة مفتاح SQLCipher عبر Keystore | بلا معالجة لخطأ `AEADBadTagException` عند استعادة نسخ | **إبقاء** |
| `shared/src/jvmMain/.../data/storage/JvmAesGcmCipher.kt` | تشفير AES-256-GCM لـ JVM | `writeKeyAtomically` يحذف الملف قبل `renameTo` (`:93-98`) | **إصلاح** |
| `shared/src/commonMain/.../data/storage/LegacyJsonMigrator.kt` | ترحيل JSON القديم إلى SQLDelight | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/.../data/storage/SqlDelightExpenseStorage.kt` | محرك التخزين الرئيسي على SQLDelight | `voidSettlement` يمسح الجدول `O(N)` (`:140-169`)؛ `saveExpense` يغيّر `sort_order` (`:44,244`) | **إصلاح** |
| `shared/src/commonMain/sqldelight/org/mohtech/app/db/RaqeemDatabase.sq` | مخطط الجداول والاستعلامات | ينقصه استعلام `selectExpenseIdBySettlementId` | **إصلاح** |
| `shared/src/commonMain/.../feature/dashboard/ui/tabs/LegalDialogs.kt` | حوارات الخصوصية والشروط وحذف الكل | لا مشاكل | **إبقاء** |
| `shared/src/commonMain/composeResources/drawable/raqeem_logo_icon.png` | شعار التطبيق | — | **إبقاء** |
| `docs/legal/` (6 ملفات: `STORE_SUBMISSION_CHECKLIST.md`, `licenses.md`, `privacy-policy.{md,html}`, `terms-of-use.{md,html}`) | وثائق المتجر والخصوصية | — | **إبقاء** |
| `docs/reports/` (20 ملفاً `stage-00..06*.md`) | تقارير مراحل عمل سابقة | — | **إبقاء** (أو أرشفة) |
| الاختبارات الجديدة (6 ملفات: `ArabicSpeechPostProcessorRegressionTest.kt`, `ArabicSpeechPostProcessorTest.kt`, `WhisperPromptBuilderTest.kt`, `TimeFormatterTest.kt`, `SqlDelightEncryptedStorageTest.kt`, `R1SecurityConfigTest.kt`) | اختبارات الوحدة والأمان والتخزين | `WhisperPromptBuilderTest` مرتبط بملف غير مستخدم | **إبقاء** (عدا `WhisperPromptBuilderTest` إذا حُذف الباني) |


---

## 4. المعمارية وتدفق البيانات (Architecture & Data Flow)

```mermaid
flowchart TD
    MIC["AudioRecord (Android) / AVAudioEngine (iOS)"] -->|"16kHz Mono PCM"| REC["AndroidRawAudioRecorder / IosRawAudioRecorder"]
    REC -->|"RMS Amplitude (100ms)"| VM["ExpenseViewModel (MVI)"]
    VM -->|"On Stop"| VAD["VoiceActivityDetector.process + chunkBySilence"]
    VAD -->|"NoSpeech / Error"| FALLBACK["PoliteFallbackSheet (Manual / Presets)"]
    VAD -->|"Speech Chunks"| DSP["AudioProcessor.preprocessForWhisper (80Hz HPF + Norm)"]
    DSP -->|"FloatArray / ShortArray"| ASR["AndroidSherpaTranscriber / SherpaOnnxSpeechEngine (FastConformer INT8)"]
    ASR -->|"Raw Arabic Text"| POST["ArabicSpeechPostProcessor.clean + TranscriptNormalizer.normalize"]
    POST -->|"Normalized Text"| NLP["LocalDialectExpenseParser.parseSpokenText (+ ArabicNumberNormalizer / BankSmsParser)"]
    NLP -->|"ExpenseBatch (Drafts)"| REVIEW["ExpenseReviewSheet + AutoBalancingSplitBar + ReceiptImagePicker"]
    REVIEW -->|"ConfirmSplitBatch"| SPLIT["ExpenseSplitSplitter.splitItem (Money + ReceivablesLedger)"]
    SPLIT -->|"1 PERSONAL + N RECEIVABLE"| REPO["LocalExpenseRepository (_expensesFlow)"]
    REPO -->|"SQL + Cipher"| DB["SqlDelightExpenseStorage -> RaqeemDatabase (SQLCipher/SQLite/Native)"]
    REPO -->|"personalExpenses (excludes RECEIVABLE!)"| REP["ReportBuilder -> XlsxWriter / PdfReportWriter -> PlatformReportBridge"]
    REPO -->|"allExpenses"| LEDGER["ReceivablesLedger -> ReceivablesScreen / 5-Sheet XLSX"]
```

**ملاحظات معمارية حرجة:**
1. **`whisper.cpp` اختفى من البناء الفعلي** وحل محله `Sherpa-ONNX`، لكن `ExpenseViewModel.kt:320-328` ما زال يبني `WhisperPromptBuilder` و`WhisperModelConfig(modelFileName = "ggml-small-q5_1.bin", beamSize = 3)` رغم تجاهل المحركين لهما.
2. **التقارير تستبعد `RECEIVABLE` (`ExpenseViewModel.kt:158`):** مما يعني أن أي دين لك على الآخرين لا يظهر في تقرير المصاريف العام أو XLSX/PDF المصاريف، ولا توجد فيه أعمدة السداد والمتبقي.
3. **التخزين المعتمد هو `SqlDelightExpenseStorage` (`App.kt:59`)** مع ترحيل تلقائي لمرة واحدة من `raqeem_expenses.json` عبر `LegacyJsonMigrator`.

---

## 5. التخزين (Storage Deep-Dive)

### 5.1 النوع الفعلي والمخطط الكامل
- **النوع الفعلي:** قاعدة بيانات علائقية محلية عبر **SQLDelight (`RaqeemDatabase`)** (`shared/src/commonMain/sqldelight/org/mohtech/app/db/RaqeemDatabase.sq:1-63`):
  1. `expenses`: `id` (PK), `title`, `amount_minor` (`INTEGER`), `my_share_minor`, `currency`, `category`, `timestamp`, `record_type`, `split_group_id`, `receipt_uri`, `payer_id`, `payer_name`, `payer_is_current_user`, `split_json` (مشفّر بـ `FieldCipher` على JVM), `proof_json` (مشفّر), `is_deleted`, `deleted_at`, `sort_order`.
  2. `ledger_allocations`: `id` (PK), `expense_id` (FK `ON DELETE CASCADE`), `party_id`, `party_name`, `amount_minor`, `ref_no`.
  3. `ledger_settlements`: `id` (PK), `allocation_id` (FK `ON DELETE CASCADE`), `expense_id` (FK `ON DELETE CASCADE`), `amount_minor`, `timestamp`, `note`, `is_voided`, `voided_at`, `void_reason`, `receipt_uri`.
  4. **8 فهارس (Indexes)** على `timestamp`، `is_deleted`، `record_type`، `split_group_id`، `sort_order`، `party_name`، `expense_id`، و`allocation_id`.
- **توافق `raqeem_expenses.json`:** يُقرأ لمرة واحدة فقط عندما `countExpenses() == 0L` عبر `LegacyJsonMigrator.ensureMigrated()` (`LegacyJsonMigrator.kt:32-66`) ثم يُنقل إلى `.migrated` أو `.corrupt` عند الفشل.

### 5.2 مكان الملفات على كل منصة
| المنصة | مسار قاعدة البيانات | مسار الملف القديم (Legacy JSON) | التشفير | الخيط (Dispatcher) |
|---|---|---|---|---|
| **Android** | `context.getDatabasePath("raqeem.db")` (`PlatformExpenseStorage.android.kt:61`) | `filesDir/raqeem_expenses.json` (`:16`) | `SQLCipher` + `AndroidKeystoreCipher` في `SharedPreferences` (`AndroidKeystoreCipher.kt:25-52`) | `Dispatchers.IO` (`:49`) |
| **JVM Desktop** | `~/.raqeem/raqeem.db` (`PlatformExpenseStorage.jvm.kt:54`) | `~/.raqeem/expenses.json` (`:55`) | `JvmAesGcmFieldCipher` بمفتاح `~/.raqeem/.raqeem_master.key` (`JvmAesGcmCipher.kt:23`) | **`null` (خلل: يعمل على خيط المستدعي)** (`:47,110`) |
| **iOS** | `Documents/raqeem.db` (`PlatformExpenseStorage.ios.kt:85`) | `Documents/raqeem_expenses.json` (`:25`) | `NSFileProtectionComplete` على مستوى الملف (`:114-143`) | **`null` (خلل: يعمل على خيط المستدعي)** (`:97-101`) |

### 5.3 الذرّية، التلف، والنسخ الاحتياطي
- **SQLite / SQLDelight:** معاملات ACID مضمونة عبر `database.transaction { ... }` (`SqlDelightExpenseStorage.kt:47,56`).
- **فجوة الذرّية المتبقية:** `JvmAesGcmFieldCipher.writeKeyAtomically` (`JvmAesGcmCipher.kt:93-98`) يحذف `keyFile` قبل `tempFile.renameTo(keyFile)`. وكذلك `JvmAppPreferences.save()` (`AppPreferences.jvm.kt:56-58`) يكتب مباشرة إلى `config.properties` دون `.tmp` ذرّي.
- **استرجاع التلف:** `LegacyJsonMigrator` يعزل JSON التالف إلى `*.corrupt` (`LegacyJsonMigrator.kt:61-63`). لكن `SqlDelightExpenseStorage.decodeExpenseRow` (`:353-358`) لا يغلّف فك التشفير أو `json.decodeFromString` بـ `runCatching`؛ صف تالف واحد يكسر `getAllExpenses()`.
- **النسخ الاحتياطي:** `allowBackup="false"` في `AndroidManifest.xml:9`، لكن غياب `android:dataExtractionRules` يسمح بنقل D2D، وإذا نُقلت `SharedPreferences` دون Android Keystore ينكسر فك تشفير SQLCipher (`AEADBadTagException`).

### 5.4 الأداء التقديري مع 100 / 1,000 / 10,000 عملية
*ملاحظة: لم تُقَس أزمنة التنفيذ الفعلي بعدد 10,000 سجل على جهاز حقيقي في هذه المرحلة (غير متحقق رقمياً)، والتقييم التالي مبني على قراءة الكود:*
- **100 عملية:** سريع جداً (< 10ms) سواء على SQLite أو في الذاكرة.
- **1,000 عملية:** `LocalExpenseRepository.initialize()` (`ExpenseRepository.kt:46-49`) يفك تشفير ويحمّل كل الصفوف (بما فيها المحذوفة منطقياً) في `_expensesFlow`، وكل عملية حفظ تعيد فرز القائمة كاملة وتكرارها.
- **10,000 عملية:**
  1. `voidSettlement()` (`SqlDelightExpenseStorage.kt:140-169`) يستدعي `selectAllExpenses()` ويفك تشفير ويحلّل `split_json` لـ **10,000 صف** لإلغاء سداد واحد (`O(N)` بدل `O(1)`).
  2. `getTodayTotal()` و`getWeeklyTotal()` (`ExpenseRepository.kt:91-118`) تمرّان على القائمة الكاملة في الذاكرة رغم وجود استعلام SQL مفهرس `sumActiveEffectiveMinorSince` (`RaqeemDatabase.sq:91-97`) غير مستخدم!
  3. على JVM: `10,000` عملية فك تشفير `AES-256-GCM` (`split_json` + `proof_json`) تعمل على خيط المستدعي (`ioDispatcher = null`).

### 5.5 مقارنة التخزين والتوصية وخطة الترحيل
| المعيار | البقاء على JSON | **SQLDelight (الوضع الحالي)** | Room KMP |
|---|---|---|---|
| **توافق KMP (Android/iOS/JVM)** | كامل | كامل (`sqlite-driver`, `native-driver`, `jdbc-driver`) | مقبول، لكن دعم Desktop/JVM وتشغيله مع SQLCipher أكثر تعقيداً |
| **الأداء عند 10,000 صف** | سيء (`O(N)` قراءة/كتابة كاملة) | ممتاز عند تفعيل استعلامات SQL المفهرسة | ممتاز |
| **التشفير** | يدوي على الملف الكامل | جاهز مع SQLCipher (Android) و`FieldCipher` (JVM) | يتطلب ربط SQLCipher يدوياً عبر `SupportSQLiteOpenHelper` |
| **الاستقرار والترحيل** | هش عند التعديلات المتزامنة | مُطبَّق ومختبَر (`SqlDelightEncryptedStorageTest.kt`) | يتطلب إعادة كتابة طبقة التخزين بالكامل |

- **التوصية الواحدة:** **البقاء على SQLDelight وتصحيح استخدامه** (لا جدوى من الهجرة إلى Room KMP أو العودة إلى JSON).
- **خطة التحسين والترحيل (ضمن SQLDelight):**
  1. إضافة استعلام `selectExpenseIdBySettlementId` في `RaqeemDatabase.sq` لتحويل `voidSettlement()` من `O(N)` إلى `O(1)`.
  2. تمرير `Dispatchers.IO` في `PlatformExpenseStorage.jvm.kt` و`PlatformExpenseStorage.ios.kt`.
  3. حفظ `sort_order` الحالي عند تعديل أو حذف مصروف موجود بدلاً من رفعه إلى `maxSortOrder + 1`.
  4. ترحيل `LocalExpenseRepository` لاستخدام `sumActiveEffectiveMinorSince` و`getActiveExpenses` بدلاً من تحميل المحذوفات في `_expensesFlow`.
  5. إضافة جدول أو صف `ledger_sequences` (أو استخلاص `MAX(ref_no)` عند الإقلاع) لحل تكرار الأرقام المرجعية في `ReceivablesLedger`.

---

## 6. المشاكل المفتوحة والمحتملة (Open & Potential Issues)

| # | الخطورة | المشكلة والدليل | خطوات إعادة الإنتاج | الحل المقترح | الجهد التقديري |
|---|---|---|---|---|---|
| 1 | **Critical** | تكرار `refNo` و`settlement` IDs عند إعادة التشغيل (`ReceivablesLedger.kt:65-69`) | أنشئ ديناً (`refNo = 101`) -> أعد تشغيل التطبيق -> أنشئ ديناً آخر -> ينتج `refNo = 101` مكرراً | حفظ العدّادين في جدول SQLDelight أو اشتقاقهما من `MAX(ref_no)` عند التهيئة مع `AtomicLong` | نصف يوم |
| 2 | **Critical** | تقارير المصاريف تستبعد `RECEIVABLE` وتخلط `amountPerPerson` و`amount` و`effectiveAmount` وتجمع العملات المختلفة (`ExpenseViewModel.kt:158,178`, `XlsxWriter.kt:277,282,298,365`, `PdfReportWriter.android.kt:172`) | سجّل فاتورة مشتركة 100 شيكل (حصتي 40، لي 60 عند أحمد) + سداد جزئي -> افتح التقرير/XLSX/PDF | تضمين الديون والسداد في التقرير الموحد (المرحلة 2.2)، توحيد `effectiveAmount`، فصل مجاميع `SUM` حسب العملة، وتهريب `currency` | 2–3 أيام |
| 3 | **Critical** | خطأ ترجمة iOS `= null` (`SherpaOnnxSpeechEngine.swift:19`) وتعطّل كتابة/مشاركة التصدير على iOS (`PlatformReportBridge.ios.kt:7-21`) | افتح مشروع `iosApp` في Xcode وشغّل البناء، أو استدعِ `writeExportFileToCache` على iOS | استبدال `null` بـ `nil`؛ تنفيذ كتابة `NSData` و`UIActivityViewController` في `PlatformReportBridge.ios.kt` | نصف يوم |
| 4 | **High** | عمل ثقيل وI/O على Main Thread (`ExpenseViewModel.kt:5,178,284,371,1028,1069,1121`, `PlatformExpenseStorage.jvm.kt:47`, `PlatformExpenseStorage.ios.kt:97`) | صدّر ملف XLSX/PDF يحوي 1000 عملية أو أجرِ تسجيل صوتي طويل على جهاز ضعيف | تمرير `Dispatchers.Default`/`IO` في `ExpenseViewModel` و`PlatformExpenseStorage.{jvm,ios}.kt` | نصف يوم |
| 5 | **High** | تسريب `trimCallbacks` وتحميل مسبق لموديل `125.55 MB` عند الإقلاع (`AndroidSherpaTranscriber.kt:63-70,132-143,217-221`) | افتح التطبيق دون تسجيل صوت: `isModelReady()` يبدأ تحميل الموديل؛ وعند إغلاق `ViewModel` يبقى `ComponentCallbacks2` مسجلاً | إلغاء التحميل المسبق من `isModelReady()` (افحص وجود الأصول فقط)، وفك تسجيل `trimCallbacks` في `release()` | ساعتان |
| 6 | **High** | تعليق الميكروفون عند خطأ `AudioRecord.read` (`AndroidWhisper.kt:107-118`) | حدوث خطأ عتادي أثناء التسجيل (`readCount < 0`) مع `handleSpeechError` لا يستدعي `stopRecording()`/`release()` | تغليف حلقة القراءة بـ `try/finally` يحرر `audioRecord` ويعيد `isRecordingState = false` | ساعة |
| 7 | **High** | `voidSettlement` يمسح الجدول كاملاً `O(N)` و`saveExpense` يغيّر `sort_order` (`SqlDelightExpenseStorage.kt:44,140-169,244`) | أنشئ 1000 مصروف ثم عدّل قديماً (يصعد للأعلى) أو ألغِ سداداً | استعلام `selectExpenseIdBySettlementId`، والحفاظ على `sort_order` الحالي عند التحديث | 3 ساعات |
| 8 | **High** | فقدان ذرّية كتابة مفتاح JVM (`JvmAesGcmCipher.kt:93-98`) وملف إعدادات JVM (`AppPreferences.jvm.kt:56-58`) | انقطاع مفاجئ أثناء كتابة `.raqeem_master.key` أو `config.properties` | استخدام `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` ومزامنة `JvmAppPreferences.save()` | ساعة |
| 9 | **High** | تداخل أسطر PDF وغياب `try/finally` (`PdfReportWriter.android.kt:185,194`) | تصدير PDF بعنوان طويل يلتف لسطرين | استخدام ارتفاع ديناميكي من `StaticLayout.height` وتغليف `PdfDocument` بـ `try/finally` | ساعتان |
| 10 | **High** | `ci.yml` ينزّل موديل Whisper القديم دون checksum و`.gitmodules` ميت (`.github/workflows/ci.yml:17,31-34`, `.gitmodules:1-3`) | تشغيل GitHub Actions CI | إزالة submodule `whisper.cpp`، تحديث CI لموديل Sherpa-ONNX مع فحص `sha256sum`، وتثبيت Actions بـ commit SHA | ساعتان |
| 11 | **Medium** | تضارب وازدواجية `TranscriptNormalizer` و`ArabicSpeechPostProcessor` (`TranscriptNormalizer.kt:85` مقابل `ArabicSpeechPostProcessor.kt:77` و`ExpenseViewModel.kt:372,400`) | إدخال كلمة "تاكسي"/"توكسي" بالصوت | دمجهما في أنبوب تطبيع واحد يُستدعى مرة واحدة في `ExpenseViewModel` | نصف يوم |
| 12 | **Medium** | `LedgerIntegrityChecker.verify` يتجاهل `PAYABLE` (`ReceivablesLedger.kt:455`) | إنشاء دين مستحق للغير (`!payer.isCurrentUser`) بقيم توزيع غير متطابقة | توسيع التحقق ليشمل كل السجلات المقسّمة `PAYABLE` و`RECEIVABLE` | ساعتان |
| 13 | **Medium** | تحريكات في مرحلة Composition/Layout (`VoiceProcessingOverlay.kt:162,359,442,567`, `SplashScreen.kt:295,465`, `RaqeemSnackbarHost.kt:196`, `ExpenseItemCard.kt:143`) | فحص Layout Inspector / Recomposition counts أثناء التشغيل | نقل التحريكات إلى `graphicsLayer` / `drawBehind` وإزالة تخصيص `Brush` من داخل الإطار | نصف يوم |
| 14 | **Medium** | `SettleAllDialog` يطلق N نوايا متتابعة (`ReceivablesScreen.kt:291`) | الضغط على "سداد الكل" لطرف عليه 10 ديون | إضافة Intent موحّد `SettleAllForParty` في `ExpenseViewModel` بعملية حفظ مجمعة | ساعتان |
| 15 | **Low** | ملفات وأكواد ميتة متبقية (`Greeting.kt`, `Platform.kt`, `ExpenseHistoryList.kt`, `WhisperPromptBuilder.kt`, `Theme.Raqeem.Starting`) | فحص المراجع عبر المشروع | حذف الملفات الميتة بعد الموافقة | ساعة |

---

## 7. الأمن والخصوصية وفق OWASP MASVS

| معيار OWASP MASVS | الحالة الحالية والأدلة | الفجوات والتوصية |
|---|---|---|
| **MASVS-STORAGE-1 (التشفير المحلي)** | Android: `SQLCipher` + `AndroidKeystoreCipher` (`AES/GCM/NoPadding`) (`AndroidKeystoreCipher.kt:25-52`). JVM: `JvmAesGcmFieldCipher` على `split_json` و`proof_json` (`JvmAesGcmCipher.kt:28-60`). iOS: `NSFileProtectionComplete` (`PlatformExpenseStorage.ios.kt:114-143`). | على JVM: الحقول الوصفية (`title`, `payer_name`, `amount_minor`) مخزّنة بنص صريح في SQLite؛ وعلى Android لا يوجد fallback إذا استُعيدت `SharedPreferences` وفشل Keystore (`AEADBadTagException`). |
| **MASVS-STORAGE-2 (النسخ الاحتياطي)** | `android:allowBackup="false"` مفعّل (`AndroidManifest.xml:9`). | **فجوة:** غياب `android:dataExtractionRules` (API 31+) يسمح بنقل البيانات جهاز-لجهاز (D2D). يجب إضافة `@xml/data_extraction_rules` بمنع `<cloud-backup>` و`<device-transfer>`. |
| **MASVS-PLATFORM-1 (FileProvider والملفات المؤقتة)** | `FileProvider` غير مصدّر (`exported="false"`) ومقيّد في `file_paths.xml:3-4` بـ `reports/` و`receipts/`. | ملفات التصدير في `cacheDir/reports` تبقى **7 أيام** (`PlatformReportBridge.android.kt:27`)، وليس 24 ساعة كما في التوثيق؛ يُنصح بتقليصها إلى 24 ساعة أو حذفها دورياً عند الإقلاع. |
| **MASVS-CODE / Injection (حقن الصيغ وXML)** | `XlsxWriter` يستخدم `t="inlineStr"` (يمنع تنفيذ صيغ Excel عند الفتح) و`escapeXml` (`XlsxWriter.kt:226-232`). | **فجوتان:** `buildSummarySheet:365` لا يمرّر `currency` عبر `escapeXml`؛ و`escapeXml` لا يزيل محارف XML 1.0 غير الصالحة (`0x00–0x1F`). كذلك `ExpenseRepository.exportCsv` (`:157-163`) لا يسبق `= + - @` بـ `'` للحماية من CSV Formula Injection. |
| **MASVS-RESILIENCE / Native & Memory** | `whisper.cpp` C++ محذوف. المحرك الحالي `sherpa-onnx-2.0.3.aar` (`arm64-v8a` فقط). | `AndroidSherpaTranscriber.kt:63-70,217-221` يسرّب `ComponentCallbacks2` (`trimCallbacks`) ويحمّل الموديل `125.55 MB` مبكراً دون داعٍ. |
| **سلامة الموديل (Model Integrity)** | `AndroidSherpaTranscriber.kt:72-79` و`SherpaOnnxSpeechEngine.swift:31-39` يفحصان وجود الملف فقط. `.github/workflows/ci.yml:34` ينزّل موديل `ggml-tiny-q5_1.bin` بلا SHA-256. | إضافة تحقق SHA-256 في CI وفي وقت البناء؛ والتحقق من حجم/ترويسة `model.int8.onnx` عند التحميل. |
| **قواعد R8 والسجلات والصلاحيات** | `isMinifyEnabled = true` و`isShrinkResources = true` (`androidApp/build.gradle.kts:44-45`)؛ `proguard-rules.pro:13-21` يحذف `android.util.Log`. صلاحية `INTERNET` **غائبة تماماً** (`AndroidManifest.xml:5-6` وتقرير الدمج `manifest-merger-release-report.txt`). | إضافة حذف `kotlin.io.ConsoleKt` (`println`) في ProGuard، وتنظيف `MainActivity` من ابتلاع الأخطاء بصمت. |
| **تثبيت الاعتماديات وSubmodule** | `libs.versions.toml:19` يستخدم `material3 = "1.12.0-alpha03"`؛ `androidApp/build.gradle.kts:17` يثبّت `core-splashscreen:1.0.1` خارج الكتالوج؛ `shared/build.gradle.kts:44` يضمّن `sherpa-onnx-2.0.3.aar` بلا hash؛ `.gitmodules:1-3` يشير إلى `whisper.cpp` الميت. | تثبيت إصدارات مستقرة، نقل `core-splashscreen` للكتالوج، حذف `.gitmodules`، وتثبيت Actions في `ci.yml` بـ commit SHA مع إضافة `distributionSha256Sum` في `gradle-wrapper.properties`. |

---

## 8. السرعة والأداء (Performance)

### ما تم قياسه vs ما لم يُقَس بعد
- **اختبارات `:shared:jvmTest`:** تم إطلاق `./gradlew :shared:jvmTest` في هذه الجلسة (ولا يزال قيد التشغيل في الخلفية `task-11` وقت كتابة هذا التقرير، لذا **غير متحقق** من نتيجته النهائية في هذا المستند حتى يكتمل).
- **أزمنة الإقلاع وزمن تحميل Sherpa-ONNX والتفريغ على جهاز حقيقي:** **غير متحقق** (تتطلب جهاز Android فعلي + `adb shell am start -W` / Macrobenchmark + طوابع زمنية حول `OfflineRecognizer` و`decode()`).

### الاختناقات المؤكدة من قراءة الكود وطريقة قياسها المقترحة
1. **زمن الإقلاع وتحميل الموديل (`AndroidSherpaTranscriber.kt:132-143`):** `isModelReady()` المستدعاة في `ExpenseViewModel.init` (`:64`) تشغّل `ensureRecognizerLocked()` الذي يحمّل موديل `125.55 MB` ONNX فور فتح التطبيق.
   - *طريقة القياس:* قياس `Time to Initial Display (TTID)` عبر `adb shell am start -W` و`Logcat` حول `OfflineRecognizer(...)` قبل وبعد إزالة التحميل المسبق من `isModelReady()`.
2. **عدد الـ Threads:** مثبت على `numThreads = 4` في `AndroidSherpaTranscriber.kt:92` و`SherpaOnnxSpeechEngine.swift:48`. على المعالجات ذات 4 أنوية صغيرة + 4 كبيرة قد يسبّب تنافساً؛ يُقاس بزمن `transcribe()` على جمل 3 و10 ثوانٍ بـ `2` مقابل `4` threads.
3. **العمل على الـ Main Thread (`ExpenseViewModel.kt:178,284,371,1028,1069,1121`):** VAD، وNLP، وبناء التقارير، وتوليد ZIP/XLSX/PDF، وحفظ الملفات كلها تعمل على `Dispatchers.Main`. وكذلك `JvmPlatformExpenseStorage` و`IosPlatformExpenseStorage` يعملان بـ `ioDispatcher = null`.
   - *طريقة القياس:* تفعيل `StrictMode.ThreadPolicy` (DiskRead/DiskWrite/CustomSlowCalls) في Debug APK، وقياس `Choreographer` dropped frames عند التصدير.
4. **Recomposition وLayout-Phase Animations:**
   - تخصيص `Brush.linearGradient` في كل إطار في `VoiceProcessingOverlay.kt:162,567` وتحريك `.height()` و`pulseGlow` في `VoiceProcessingOverlay.kt:359,442`.
   - تحريك `Modifier.fillMaxWidth(fraction = progressAnim.value)` في `RaqeemSnackbarHost.kt:196` و`Modifier.scale(...)` في `ExpenseItemCard.kt:143` و`SplashScreen.kt:295,465`.
   - *طريقة القياس:* Layout Inspector Recomposition Counts في Android Studio + `adb shell dumpsys gfxinfo <pkg> framestats`.
5. **القوائم:** `HomeTab.kt:150`, `HistoryTab.kt:218,236`, `ReceivablesScreen.kt:417,593,638` تستخدم `key` في `LazyColumn` (جيد).

---

## 9. الحجم (APK / AAB Size Analysis)

### القياس الفعلي للملفات على القرص
1. **ملف Release AAB الحالي (مبني مع Sherpa-ONNX): `androidApp/build/outputs/bundle/release/androidApp-release.aab` = `112.06 MB` (`117,502,226` بايت)**
   - `base/assets/` (5 ملفات): **`94.47 MB` مضغوط / `126.17 MB` غير مضغوط** (منها `model.int8.onnx` = `125.55 MB` خام على القرص، و`cairo.ttf` = `0.57 MB` خام، و`tokens.txt` = `0.01 MB`).
   - `base/lib/arm64-v8a/` (6 ملفات `.so`): **`12.91 MB` مضغوط / `33.47 MB` غير مضغوط** (من `sherpa-onnx-2.0.3.aar`: `libonnxruntime.so` `21.22 MB` خام / `7.59 MB` مضغوط، `libsherpa-onnx-jni.so` `5.14 MB` خام / `2.16 MB` مضغوط، `libsherpa-onnx-c-api.so` `4.82 MB` خام / `2.08 MB` مضغوط، `libsherpa-onnx-cxx-api.so` `0.26 MB` خام / `0.09 MB` مضغوط، بالإضافة إلى `libsqlcipher.so` `~2.01 MB`).
   - `base/dex/` (`classes.dex`): **`1.62 MB` مضغوط / `3.29 MB` غير مضغوط**.
   - `base/res/`: **`0.00 MB` مضغوط / `0.01 MB` غير مضغوط**.
   - `other` (`BUNDLE-METADATA` وغيرها): **`3.04 MB` مضغوط / `42.68 MB` غير مضغوط**.
   - **الحجم التقديري بعد التثبيت على Android (`arm64-v8a`):** **`~163 MB`** (`126.17 MB` أصول غير مضغوطة + `33.47 MB` مكتبات `.so` + `3.29 MB` DEX)، إضافةً إلى ~130 MB RAM وقت تشغيل ONNX.
2. **ملف Release APK القديم على القرص (من بناء `whisper.cpp` السابق): `androidApp-release-unsigned.apk` = `79.25 MB`** (`ggml-tiny.bin` `74.09 MB`، `libsqlcipher.so` `2.01 MB`، `libwhisper.so` `1.06 MB`، `classes.dex` `1.52 MB` مضغوط). (لم يُعَد بناء APK بعد الانتقال إلى Sherpa-ONNX؛ إذا بُني الآن فسيكون حجمه ~141 MB بسبب `noCompress` على `onnx`).

### اقتراحات تقليص الحجم والتوفير المتوقع
| الاقتراح | التوفير المتوقع في AAB / APK | التوفير بعد التثبيت |
|---|---|---|
| **1. نقل `model.int8.onnx` إلى Play Asset Delivery (`install-time` أو `on-demand`) أو موديل أصغر مقطّع/مكمّم** | ~`94 MB` من حجم base AAB الأساسي (أو ~`60–80 MB` مع موديل أصغر) | ~`125 MB` إذا كان `on-demand` (أو نفس الحجم في `install-time` مع تجاوز حد 150MB للـ base) |
| **2. تصفية `sherpa-onnx-2.0.3.aar` لعدم تضمين ABI غير مستهدفة (مطبّق في `abiFilters` على Android، لكن الـ AAR يحوي 4 ABIs بحجم `49.98 MB` في المستودع)** | `0 MB` في APK النهائي (بسبب `abiFilters`) لكن يوفّر ~`38 MB` من حجم المستودع | `0 MB` |
| **3. تفعيل R8 Full Mode + إزالة `compose.uiTooling` من `androidMain` (`shared/build.gradle.kts:46`) وحذف الملفات الميتة** | ~`0.2–0.5 MB` من DEX | ~`0.4–1.0 MB` |
| **4. تقليص نطاقات خط `cairo.ttf` (Subset Arabic + Latin + Digits فقط عبر `fonttools`)** | ~`0.15–0.20 MB` مضغوط | ~`0.30–0.40 MB` خام |

---

## 10. النظافة (Dead Code & Unused Artifacts — دون حذف أي شيء قبل الموافقة)

1. **ملفات ومجلدات ميتة من القالب أو البنية السابقة:**
   - `shared/src/commonMain/kotlin/org/mohtech/app/Greeting.kt` و`GreetingUtil.kt` و`Platform.kt` (+ `.android.kt`, `.jvm.kt`, `.ios.kt`) — **الدليل:** لا تستدعيها أي شاشة إنتاجية (`Greeting.kt` لا يستدعيها أحد).
   - `shared/src/commonMain/composeResources/drawable/compose-multiplatform.xml` — **الدليل:** شعار القالب غير مستخدم في أي composable.
   - `shared/src/commonMain/kotlin/org/mohtech/app/feature/dashboard/ui/ExpenseHistoryList.kt` — **الدليل:** 0 مستدعين (`HomeTab` و`HistoryTab` يستخدمان `ExpenseItemCard` مباشرة).
   - `shared/src/commonMain/kotlin/org/mohtech/app/ai/whisper/WhisperPromptBuilder.kt` (+ `WhisperPromptBuilderTest.kt`) — **الدليل:** يُمرر إلى `WhisperModelConfig.initialPrompt` الذي يتجاهله كل من `AndroidSherpaTranscriber.kt:164` و`WhisperStubs.ios.kt:25`.
   - `WhisperNativeContextBridge` في `WhisperContracts.kt:64-87` — **الدليل:** بقايا `whisper.cpp` لا تُستدعى في أي كود إنتاجي.
   - `.gitmodules:1-3` ومسارات `androidApp/src/main/cpp/*` و`VoiceEngine*.kt` و`WhisperContextLifecycleTest.kt` المحذوفة محلياً وبقيت في Git index.
2. **ازدواجية وتشعب في NLP والوثائق والسكربتات:**
   - `TranscriptNormalizer.kt` و`ArabicSpeechPostProcessor.kt` يؤديان وظيفة متداخلة مع تعارض قواعد (`"توكسي"->"تاكسي"` مقابل `"تاكسي"->"تكسي"`).
   - `scripts/generate_promo_video.py` و`scripts/test_recorder.js` (مكررة/تجريبية قديمة).
   - `AUDIT_REPORT.md` و`docs/WHISPER_ARCHITECTURE_GUIDE.md` (توثق بنية منتهية).
3. **موارد واعتماديات غير مستغلة:**
   - `Theme.Raqeem.Starting` (`themes.xml:12-16`) و`androidx.core:core-splashscreen:1.0.1` (`androidApp/build.gradle.kts:17`) — غير مربوطين في `AndroidManifest.xml:14` أو `MainActivity.kt`.
   - `ExpenseContract.kt:90,137-138,188-189` (`showBudgetEditor`, `OpenBudgetEditor`, `ShareReportFile`, `SaveReportFile`) — غير مستخدمة في `MainShell` أو `ExpenseViewModel`.
   - `androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk` بقايا بناء `whisper.cpp` القديم.

---

## 11. التجربة التفاعلية (Motion & Haptics — بلا مكتبات ثقيلة ومع دعم Reduce Motion)

لجعل الحركة تخدم الفهم المالي والمحاسبي لا للزينة فقط، مع الحفاظ على 60fps وتجاوز مشاكل Composition/Layout الحالية:

1. **موجة صوتية حية (Live Acoustic Waveform):**
   - **الفائدة:** تؤكد للمستخدم لحظياً أن الميكروفون يلتقط صوته ولا يوجد صمت/تعليق.
   - **التنفيذ:** الاستفادة من `VoiceRecordButton.kt` (`drawBehind`) وقراءة `recordingAmplitude` داخل `Canvas` / `drawBehind` فقط (شريط أو حلقات متحدة المركز تتناسب مع RMS)، دون أي تخصيص `Brush` أو `.height()` داخل الـ composition.
   - **الأثر على الأداء:** شبه معدوم (Draw phase فقط، 0 recompositions/frame).
2. **ظهور البنود المستخرجة بالتتابع (Staggered Extraction Reveal):**
   - **الفائدة:** يربط ذهنياً بين الجملة المنطوقة وتفكيكها إلى بنود منفصلة في `ExpenseReviewSheet`.
   - **التنفيذ:** `AnimatedVisibility` + `graphicsLayer { translationY; alpha }` بفاصل 45ms لكل بطاقة `ReviewItemCard`، مع `RaqeemHaptics.tick()` خفيف عند ظهور كل بند.
   - **الأثر على الأداء:** منخفض جداً (GPU transform layer فقط على آخر 3–5 بطاقات ظاهرة).
3. **انتقال حالة الدين إلى "مسدد" (Settlement State Morph):**
   - **الفائدة:** إحساس ملموس بإغلاق الالتزام المالي.
   - **التنفيذ:** تلوين شارة الحالة بـ `animateColorAsState` نحو Emerald (`0xFF00C48C`)، وتحريك شريط التقدم بـ `graphicsLayer { scaleX = progress }` (بدل تغيير العرض)، وتحديث المبلغ المتبقي عبر `RollingNumberTicker` الموجود مع `RaqeemHaptics.success()`.
   - **الأثر على الأداء:** خفيف جداً (RenderNode `scaleX` + لون واحد).
4. **سحب البند للسداد أو الحذف مع Undo (`Swipe-to-Settle / Delete`):**
   - **الفائدة:** سرعة الإجراء بيد واحدة مع أمان كامل للتراجع.
   - **التنفيذ:** تعديل `ExpenseItemCard.kt:143` لنقل `scale` إلى `graphicsLayer` وتطبيق نفس النمط على بطاقات الديون في `ReceivablesScreen` للسحب السريع نحو "سداد كامل"، مع `RaqeemSnackbarHost` (بعد إصلاح شريط التقدم من `fillMaxWidth(fraction)` في `:196` إلى `graphicsLayer { scaleX }`) لمدة 6 ثوانٍ للتراجع.
   - **الأثر على الأداء:** يزيل relayout الـ 60fps الموجود حالياً في `RaqeemSnackbarHost.kt:196` و`ExpenseItemCard.kt:143`.
5. **دعم تقليل الحركة (`Reduce Motion`):**
   - توفير `LocalReduceMotion` (يقرأ `Settings.Global.ANIMATOR_DURATION_SCALE == 0f` على Android / `UIAccessibility.isReduceMotionEnabled` على iOS)، وعند تفعيله تستبدل حركات الانزلاق والدوران وتدرج `RollingNumberTicker` بـ `snap()` فوري أو `fade` بسيط (`100ms`).
6. **مزامنة الـ Haptics والرسوم:**
   - ربط `WeeklySpendingChart` الموجود بـ `RaqeemHaptics.tick()` عند انتقال السحب (RTL scrubbing) بين يوم وآخر، وتوحيد اهتزاز التأكيد عند `ConfirmSplitBatch` و`RecordSettlement`.

---

## 12. خارطة طريق مرتبة حسب (الأثر ÷ الجهد)

| الترتيب | البند | الأثر | الجهد | التوافق مع المرحلة 2 |
|---|---|---|---|---|
| **1** | **إصلاح `ReceivablesLedger` (`refNoSequence`/`settlementSequence`) + `JvmAesGcmCipher` الذرّي + `voidSettlement` `O(1)` + الحفاظ على `sort_order`** | Critical (سلامة البيانات ومنع التكرار) | منخفض–متوسط | المرحلة **2.1** |
| **2** | **إصلاح `AndroidSherpaTranscriber` (إزالة preload عند الإقلاع + إلغاء تسجيل `trimCallbacks`) + حماية `AudioRecord` في `finally`** | High (سرعة الإقلاع ومنع تسريب الذاكرة وتعليق الميكروفون) | منخفض | المرحلة **2.4** |
| **3** | **تضمين الديون والسداد داخل تقرير المصاريف الموحد (الشاشة + XLSX + PDF) وتصحيح `effectiveAmount` وفصل العملات** | Critical (دقة التقارير المحاسبية) | مرتفع | المرحلة **2.2** |
| **4** | **نقل التصدير وVAD/NLP وبناء التقارير إلى `Dispatchers.Default`/`IO` وتفعيل `ioDispatcher` لـ JVM وiOS** | High (إزالة تجمّد UI على Main Thread) | منخفض | المرحلة **2.4** |
| **5** | **إصلاح خطأ ترجمة iOS (`SherpaOnnxSpeechEngine.swift:19`) وإصلاح `PlatformReportBridge.ios.kt` و`PdfReportWriter.android.kt`** | High (تشغيل iOS وتصحيح PDF) | منخفض–متوسط | المرحلة **2.1 / 2.2** |
| **6** | **إغلاق فجوات الأمن والـ CI (`dataExtractionRules`، تهريب `XlsxWriter`/`exportCsv`، حذف `.gitmodules` الميت، SHA-256 checksum في `ci.yml`)** | High (OWASP MASVS + موثوقية CI) | منخفض | المرحلة **2.4** |
| **7** | **تجربة (Spike) ومطابقة الإيصال على الجهاز (20 إيصالاً حقيقياً: Tesseract `ara+eng` مقابل ML Kit اللاتيني)** | High (ميزة أساسية جديدة) | متوسط–مرتفع | المرحلة **2.3** |
| **8** | **دمج `TranscriptNormalizer` + `ArabicSpeechPostProcessor` وحذف الكود الميت وتقليص الحجم (Subset `cairo.ttf` / Play Asset Delivery)** | Medium (نظافة الكود وتقليص الحجم) | متوسط | المرحلة **2.4** |
| **9** | **ترقية الحركات (`graphicsLayer` في `Snackbar`/`ExpenseItemCard`/`VoiceProcessingOverlay` + السحب للسداد + `Reduce Motion`)** | Medium (تجربة 60fps وإتاحة) | متوسط | المرحلة **2.4** |

---

> **توقف المرحلة 1:** انتهى التدقيق (قراءة فقط — لم يُعدَّل أي كود برمجي في المستودع، واقتصر الإنشاء على هذا التقرير `docs/FULL_AUDIT.md`). بانتظار موافقتك قبل البدء بالمرحلة 2.
