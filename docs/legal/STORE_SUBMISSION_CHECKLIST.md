# قائمة التحقق لنشر التطبيق في المتاجر — Store Submission Checklist (Raqeem / رقيم)

> **تنبيه مهم قبل النشر (Developer Pre-Publish Action):**
> 1. استبدل البريد الوهمي **`support@raqeem.app`** ببريد الدعم الفعلي الخاص بك في:
>    - `docs/legal/privacy-policy.html` و `docs/legal/privacy-policy.md`
>    - `docs/legal/terms-of-use.html` و `docs/legal/terms-of-use.md`
>    - حوارات «الخصوصية والقانونية» داخل التطبيق (`LegalDialogs.kt`)
> 2. ارفع ملفَي `docs/legal/privacy-policy.html` و`docs/legal/terms-of-use.html` على GitHub Pages (أو أي استضافة ثابتة تدعم HTTPS) وضع الروابط المباشرة في Google Play Console وApp Store Connect.

---

## 1. استمارة أمان البيانات في Google Play (Google Play Data Safety Form)

استخدم الإجابات الدقيقة التالية في لوحة تحكم **Google Play Console → App content → Data safety**:

| القسم / السؤال | الإجابة المطلوبة | التوضيح التقني للمراجعة |
|---|---|---|
| **Does your app collect or share any of the required user data types?** | **No** (لا يجمع ولا يشارك أي بيانات) | التطبيق لا يحتوي على `android.permission.INTERNET`؛ جميع البيانات المالية والصوتية تبقى محلياً على الجهاز فقط. |
| **Is all of the user data collected by your app encrypted in transit?** | *غير منطبق / N/A* (تلقائياً عند اختيار No) | لا يوجد نقل بيانات عبر الشبكة إطلاقاً. |
| **Do you provide a way for users to request that their data is deleted?** | **Yes** (أو حسب إتاحة الحقل: متاح محلياً داخل التطبيق) | يمكن للمستخدم مسح جميع بياناته فوراً عبر: **الإعدادات ← الخصوصية والقانونية ← مسح جميع البيانات المحلية**، أو عبر إلغاء تثبيت التطبيق. |
| **Audio / Microphone (`RECORD_AUDIO`)** | **Not collected** (معالجة مؤقتة محلية فقط) | الصوت يُعالج محلياً عبر Sherpa-ONNX / Whisper.cpp ولا يغادر الجهاز، ويُحذف الملف الصوتي المؤقت (`raqeem_voice_temp`) فور إتمام المراجعة أو إلغائها. |
| **Financial info / App activity / Device IDs** | **Not collected / Not shared** | لا توجد حسابات سحابية، ولا تحليلات، ولا إعلانات، ولا ملفات تعريف ارتباط. |
| **Privacy Policy URL** | `https://<your-domain-or-github-pages>/privacy-policy.html` | رابط صفحة `docs/legal/privacy-policy.html` المستضافة عبر HTTPS. |

### مبرر الأذونات في Google Play Console (Permissions Declaration)
* `android.permission.RECORD_AUDIO`: يُستخدم فقط عندما يضغط المستخدم على زر الإملاء الصوتي لتسجيل مصاريفه اليومية محلياً دون إنترنت.
* `android.permission.VIBRATE`: ردود فعل لمسية (Haptic feedback) عند بدء/إيقاف التسجيل الصوتي وتأكيد العمليات.
* `android.permission.INTERNET`: **غير موجود** في `AndroidManifest.xml` (ميزة أمان رئيسية تضمن عدم خروج أي بيانات).

---

## 2. بطاقة الخصوصية في Apple App Store (App Privacy Nutrition Label)

في **App Store Connect → App Privacy**:

1. عند سؤال **"Do you or your third-party partners collect data from this app?"**:
   * اختر: **No, we do not collect data from this app** (**Data Not Collected**).
2. **التأكيدات المطلوبة:**
   * **Data Used to Track You:** None (لا يوجد تتبع، ولا AppTrackingTransparency).
   * **Data Linked to You:** None.
   * **Data Not Linked to You:** None.
   * **معالجة الصوت محلياً:** البيانات الصوتية تُعالج محلياً بالكامل على الجهاز وتُحذف ذاكرة الصوت المؤقتة فور انتهاء المراجعة، ولا تُرسل لأي خادم، وبالتالي لا تُعد «بيانات مجمّعة» وفق إرشادات Apple App Privacy.
3. **روابط المتجر المطلوبة:**
   * **Privacy Policy URL:** رابط `privacy-policy.html` على HTTPS.
   * **Terms of Use / Support URL:** رابط `terms-of-use.html` وصفحة الدعم (مع بريد الدعم الفعلي بدلاً من `support@raqeem.app`).

---

## 3. متطلب iOS `Info.plist` (`NSMicrophoneUsageDescription`)

يجب التأكد من وجود مفتاح `NSMicrophoneUsageDescription` داخل `iosApp/iosApp/Info.plist` قبل الرفع إلى App Store Connect (وإلا سيرفض نظام المراجعة الآلي النسخة فوراً):

```xml
<key>NSMicrophoneUsageDescription</key>
<string>يحتاج تطبيق رقيم إلى الوصول للميكروفون لتحويل إملائك الصوتي للمصاريف إلى نص محلياً على جهازك دون اتصال بالإنترنت، ويتم حذف التسجيل المؤقت فور انتهاء المراجعة.</string>
```

> **ملاحظة:** تم التحقق من `iosApp/iosApp/Info.plist`؛ تأكد من أن فريق iOS/UI أضاف هذا المفتاح قبل الأرشفة في Xcode.

---

## 4. قائمة مراجعة سريعة قبل الرفع (Final Pre-Flight)
- [ ] استبدال `support@raqeem.app` ببريد الدعم الحقيقي في جميع ملفات `docs/legal/` وداخل التطبيق.
- [ ] استضافة `privacy-policy.html` و`terms-of-use.html` على GitHub Pages (مجلد `docs/legal/`) والتحقق من عمل الروابط عبر HTTPS على الجوال.
- [ ] التحقق من بقاء `android:allowBackup="false"` وعدم إضافة `INTERNET` في `AndroidManifest.xml`.
- [ ] التحقق من ظهور إسناد **NVIDIA FastConformer Arabic CTC (CC-BY-4.0)** و**Sherpa-ONNX** و**whisper.cpp** و**Cairo Font** في شاشة «التراخيص والمصادر المفتوحة» داخل التطبيق.
