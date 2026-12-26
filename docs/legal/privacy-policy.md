<!-- DEVELOPER NOTE: Replace `support@raqeem.app` with your real support email address before publishing to Google Play or Apple App Store. -->

# سياسة الخصوصية — تطبيق رقيم (Raqeem)

**آخر تحديث:** ديسمبر 2026  
**المطور / جهة التواصل:** فريق رقيم — `support@raqeem.app` *(ملاحظة للمطور: استبدل هذا البريد ببريد الدعم الفعلي قبل النشر)*

> **ملخص سريع:** تطبيق **رقيم (Raqeem)** يعمل **100% دون اتصال بالإنترنت (Offline-First)**. لا نجمع بياناتك، لا نرسل صوتك أو مصاريفك إلى أي خادم سحابي، ولا نستخدم أي أدوات تحليلات أو ملفات تعريف ارتباط (Cookies) أو تتبع إعلاني.

---

## 1. مبدأ العمل دون إنترنت (صفر خوادم)
* لا يطلب تطبيق رقيم إذن الاتصال بالإنترنت (`android.permission.INTERNET` غير موجود في التطبيق).
* جميع عمليات تسجيل المصاريف، دفتر المستحقات، تحليل النصوص، والتقارير تتم **محلياً بالكامل على جهازك فقط**.
* لا توجد أي خوادم سحابية تابعة لنا أو لأي طرف ثالث تستقبل أو تخزن بياناتك المالية.

## 2. الميكروفون والمعالجة الصوتية المحلية (`RECORD_AUDIO`)
* يطلب التطبيق إذن الوصول إلى الميكروفون (`RECORD_AUDIO` على Android و`NSMicrophoneUsageDescription` على iOS) **فقط** عندما تضغط على زر التسجيل الصوتي لإملاء مصاريفك.
* تتم معالجة الصوت وتحويله إلى نص **محلياً على جهازك** عبر محركات الذكاء الاصطناعي المدمجة (**Sherpa-ONNX** و**Whisper / whisper.cpp**).
* يُحتفظ بالتسجيل الصوتي المؤقت في ذاكرة التخزين المؤقتة على جهازك فقط أثناء عرض شاشة مراجعة المصروف (لإتاحة الاستماع والتحقق)، ويتم **حذف ملف الصوت المؤقت فورياً وتلقائياً** بمجرد اعتماد المصروف، أو إغلاق شاشة المراجعة، أو إلغاء التسجيل، أو إعادة تشغيل التطبيق.
* لا يتم إرسال أي تسجيل صوتي عبر الشبكة مطلقاً.

## 3. البيانات المخزنة محلياً على جهازك
* تُحفظ سجلات المصاريف، التصنيفات، الميزانية، ودفتر المستحقات محلياً في قاعدة بيانات التطبيق على جهازك (مع دعم التشفير المحلي عبر SQLCipher على Android).
* إذا قمت بإرفاق صورة إيصال أو تصدير تقرير (Excel أو PDF)، فإن هذه الملفات تُنشأ وتُحفظ محلياً على جهازك ولا تُشارك إلا إذا اخترت أنت مشاركتها يدوياً عبر تطبيقات جهازك.

## 4. انعدام التحليلات والتتبع وملفات تعريف الارتباط
* لا يحتوي التطبيق على أي حزم تحليلات (Analytics SDKs)، ولا إعلانات، ولا ملفات تعريف ارتباط (Cookies)، ولا تقنيات تتبع عبر التطبيقات أو المواقع.
* لا نجمع أي بيانات شخصية، أو معرفات أجهزة، أو مواقع جغرافية.

## 5. حذف البيانات والتحكم الكامل بها
لأن بياناتك محفوظة على جهازك فقط، فإنك تملك السيطرة الكاملة عليها في أي وقت:
1. **من داخل التطبيق:** انتقل إلى **الإعدادات ← الخصوصية والقانونية ← مسح جميع البيانات المحلية**، ثم أكّد العملية لحذف جميع المصاريف ودفتر المستحقات وذاكرة الصوت المؤقتة فوراً.
2. **عبر إزالة التطبيق:** يؤدي إلغاء تثبيت تطبيق رقيم من جهازك إلى حذف جميع بيانات التطبيق وقاعدة البيانات المحلية نهائياً.

## 6. خصوصية الأطفال
التطبيق موجه لإدارة المصاريف الشخصية ولا يجمع أي بيانات من أي مستخدم، بما في ذلك الأطفال دون سن 13 عاماً.

## 7. التعديلات على سياسة الخصوصية
في حال تحديث هذه السياسة مستقبلاً، سيتم نشر النسخة المحدثة في هذه الصفحة وتحديث تاريخ «آخر تحديث» أعلاه.

## 8. تواصل معنا
لأي استفسار يتعلق بالخصوصية، يرجى مراسلتنا على:  
**`support@raqeem.app`** *(ملاحظة للمطور: استبدل هذا البريد ببريد الدعم الفعلي قبل النشر)*

---

# Privacy Policy — Raqeem (رقيم)

**Last Updated:** December 2026  
**Developer Contact:** Raqeem Team — `support@raqeem.app` *(Developer Note: Replace this placeholder email with your real support email before publishing.)*

> **TL;DR:** **Raqeem (رقيم)** is **100% Offline-First**. We do not collect your data, we never upload your voice or financial records to any cloud server, and we use zero analytics, zero cookies, and zero tracking SDKs.

---

## 1. 100% Offline Architecture (Zero Cloud Servers)
* Raqeem does **not** request network/internet access (`android.permission.INTERNET` is not declared in the app).
* All expense logging, shared-ledger calculations, natural-language dialect parsing, and report generation happen **strictly on your device**.
* No cloud servers owned by us or any third party receive, store, or process your financial data.

## 2. Microphone & On-Device Speech Processing (`RECORD_AUDIO`)
* Raqeem requests microphone permission (`RECORD_AUDIO` on Android / `NSMicrophoneUsageDescription` on iOS) **only** when you tap the voice recording button to dictate expenses.
* Audio is transcribed **100% locally on your device** using embedded offline speech engines (**Sherpa-ONNX** and **Whisper / whisper.cpp**).
* Temporary voice audio is held only in local temporary cache while the expense review sheet is open (so you can play it back to verify accuracy) and is **deleted immediately** upon confirming the expense, dismissing/canceling the review sheet, or restarting the app.
* Audio never leaves your device.

## 3. Local Storage Only
* Your expenses, categories, budgets, and receivables ledger are stored locally in the app's on-device database (with local encryption support via SQLCipher on Android).
* Receipt attachments and exported reports (Excel / PDF) are generated locally on your device and are only shared when you explicitly initiate a share action.

## 4. Zero Analytics, Cookies, or Tracking
* Raqeem contains **no** analytics SDKs, **no** advertising networks, **no** cookies, and **no** cross-app or cross-site tracking.
* We do not collect personal identifiers, device IDs, or location data.

## 5. Data Deletion & User Control
Because all data resides exclusively on your device, you can delete everything at any time:
1. **In-App Deletion:** Go to **Settings → Privacy & Legal (الخصوصية والقانونية) → Clear All Local Data (مسح جميع البيانات المحلية)** and confirm to immediately wipe all local expenses, ledger records, and temporary voice cache.
2. **Uninstalling the App:** Uninstalling Raqeem permanently removes the app and its local database from your device.

## 6. Children's Privacy
Raqeem is a personal finance utility and does not collect personal data from anyone, including children under 13.

## 7. Changes to This Policy
If we update this Privacy Policy, the revised version will be posted here with an updated "Last Updated" date.

## 8. Contact Us
For privacy questions, please contact:  
**`support@raqeem.app`** *(Developer Note: Replace this placeholder email with your real support email before publishing.)*
