package org.mohtech.app.feature.dashboard.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.mohtech.app.core.haptics.HapticKind
import org.mohtech.app.core.haptics.LocalRaqeemHaptics
import org.mohtech.app.core.theme.RaqeemColors
import org.mohtech.app.core.ui.RaqeemIcons

enum class LegalDialogType {
    PRIVACY_POLICY,
    TERMS_OF_USE,
    OPEN_SOURCE_LICENSES,
    SUPPORT_CONTACT
}

private data class LegalSectionItem(
    val title: String,
    val body: String,
    val badge: String? = null
)

@Composable
fun LegalInfoDialog(
    type: LegalDialogType,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalRaqeemHaptics.current

    val titleText = when (type) {
        LegalDialogType.PRIVACY_POLICY -> "سياسة الخصوصية"
        LegalDialogType.TERMS_OF_USE -> "شروط الاستخدام"
        LegalDialogType.OPEN_SOURCE_LICENSES -> "التراخيص والمصادر المفتوحة"
        LegalDialogType.SUPPORT_CONTACT -> "التواصل والدعم"
    }

    val subtitleText = when (type) {
        LegalDialogType.PRIVACY_POLICY -> "معالجة محلية ١٠٠٪ دون خوادم سحابية"
        LegalDialogType.TERMS_OF_USE -> "ضوابط استخدام تطبيق رقيم"
        LegalDialogType.OPEN_SOURCE_LICENSES -> "المكتبات والنماذج المستخدمة في رقيم"
        LegalDialogType.SUPPORT_CONTACT -> "قنوات الدعم الفني وملاحظات الخصوصية"
    }

    val sections = remember(type) {
        when (type) {
            LegalDialogType.PRIVACY_POLICY -> listOf(
                LegalSectionItem(
                    title = "الميكروفون والمعالجة الصوتية المحلية",
                    body = "يُستخدم إذن الميكروفون فقط عند ضغطك على زر التسجيل الصوتي لإدخال المصاريف. تتم معالجة الصوت وتحويله إلى نص محلياً بالكامل على جهازك، ويُحذف الملف الصوتي المؤقت تلقائياً فور تأكيد المصروف أو إغلاق شاشة المراجعة."
                ),
                LegalSectionItem(
                    title = "التخزين المحلي وعدم جمع البيانات",
                    body = "تُحفظ جميع المصاريف والذمم والتقارير وإعدادات الميزانية محلياً على جهازك فقط. لا يحتوي رقيم على حسابات مستخدمين أو تحليلات تتبع أو إعلانات، ولا يرسل أي بيانات مالية أو صوتية عبر الإنترنت."
                ),
                LegalSectionItem(
                    title = "التحكم الكامل وحذف البيانات",
                    body = "يمكنك تصدير بياناتك أو مسح جميع البيانات المحلية والملفات الصوتية المؤقتة في أي وقت من خلال خيار «مسح جميع البيانات المحلية» في تبويب الإعدادات."
                )
            )
            LegalDialogType.TERMS_OF_USE -> listOf(
                LegalSectionItem(
                    title = "طبيعة التطبيق",
                    body = "رقيم أداة شخصية لتتبع المصاريف والذمم المالية اليومية بالاعتماد على الإدخال الصوتي واليدوي المحلي. لا يقدم التطبيق استشارات مالية أو محاسبية أو قانونية رسمية."
                ),
                LegalSectionItem(
                    title = "مسؤولية البيانات والنسخ الاحتياطي",
                    body = "نظراً لأن جميع البيانات تُخزن محلياً على جهازك دون مزامنة سحابية، فإنك مسؤول عن مراجعة دقة القيود المستخرجة صوتياً وعن الاحتفاظ بنسخ احتياطية عبر ميزة التصدير قبل حذف التطبيق أو مسح بياناته."
                ),
                LegalSectionItem(
                    title = "الاستخدام المشروع",
                    body = "يُتاح التطبيق للاستخدام الشخصي والمشترك المشروع وفق القوانين المحلية المعمول بها، مع احترام حقوق الملكية الفكرية والتراخيص المفتوحة المضمنة."
                )
            )
            LegalDialogType.OPEN_SOURCE_LICENSES -> listOf(
                LegalSectionItem(
                    title = "NVIDIA FastConformer",
                    badge = "CC-BY-4.0",
                    body = "نموذج التعرف الصوتي على اللغة العربية المستخدم للتفريغ الصوتي المحلي على الجهاز، مرخص بموجب رخصة المشاع الإبداعي CC-BY-4.0."
                ),
                LegalSectionItem(
                    title = "Sherpa-ONNX",
                    badge = "Apache-2.0",
                    body = "محرك الاستدلال الصوتي المحلي على الجهاز (On-Device Speech Inference)، مرخص بموجب رخصة Apache License 2.0."
                ),
                LegalSectionItem(
                    title = "Cairo Font",
                    badge = "OFL 1.1",
                    body = "خط القاهرة العربي واللاتيني المستخدم في واجهات رقيم، مرخص بموجب رخصة SIL Open Font License 1.1."
                )
            )
            LegalDialogType.SUPPORT_CONTACT -> listOf(
                LegalSectionItem(
                    title = "البريد الإلكتروني للدعم الفني",
                    badge = "support@raqeem.app",
                    body = "للاستفسارات التقنية أو الإبلاغ عن أخطاء في تحليل اللهجات العربية أو طلبات الخصوصية وحقوق البيانات، يمكنك مراسلتنا مباشرة على البريد الإلكتروني support@raqeem.app."
                ),
                LegalSectionItem(
                    title = "نصيحة عند إرسال بلاغ",
                    body = "نظراً لعدم وجود تتبع سحابي، يُفضل ذكر نوع الجهاز وإصدار النظام ووصف العبارة أو الشاشة التي واجهت فيها المشكلة دون إرسال أي بيانات مالية حساسة."
                )
            )
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Dialog(
            onDismissRequest = {
                haptics.perform(HapticKind.TICK)
                onDismiss()
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = true
            )
        ) {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 460.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(RaqeemColors.SurfaceCard)
                        .border(1.dp, RaqeemColors.HairlineBorder, RoundedCornerShape(24.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(RaqeemColors.EmeraldGreen.copy(alpha = 0.12f))
                                    .border(1.dp, RaqeemColors.EmeraldGreen.copy(alpha = 0.3f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                when (type) {
                                    LegalDialogType.PRIVACY_POLICY -> RaqeemIcons.Shield(size = 20.dp, tint = RaqeemColors.EmeraldGreen)
                                    LegalDialogType.TERMS_OF_USE -> RaqeemIcons.List(size = 20.dp, tint = RaqeemColors.EmeraldGreen)
                                    LegalDialogType.OPEN_SOURCE_LICENSES -> RaqeemIcons.Check(size = 20.dp, tint = RaqeemColors.EmeraldGreen)
                                    LegalDialogType.SUPPORT_CONTACT -> RaqeemIcons.Users(size = 20.dp, tint = RaqeemColors.EmeraldGreen)
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = titleText,
                                    color = RaqeemColors.TextPrimary,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = subtitleText,
                                    color = RaqeemColors.TextTertiary,
                                    fontSize = 12.sp
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = false, color = RaqeemColors.TextSecondary),
                                    onClick = {
                                        haptics.perform(HapticKind.TICK)
                                        onDismiss()
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            RaqeemIcons.Close(size = 18.dp, tint = RaqeemColors.TextSecondary)
                        }
                    }

                    // Scrollable Content
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        sections.forEach { section ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(RaqeemColors.SurfaceElevated)
                                    .border(1.dp, RaqeemColors.HairlineBorder, RoundedCornerShape(14.dp))
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = section.title,
                                        color = RaqeemColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (section.badge != null) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(RaqeemColors.EmeraldGreen.copy(alpha = 0.14f))
                                                .border(
                                                    1.dp,
                                                    RaqeemColors.EmeraldGreen.copy(alpha = 0.28f),
                                                    RoundedCornerShape(8.dp)
                                                )
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = section.badge,
                                                color = RaqeemColors.EmeraldGreen,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }

                                Text(
                                    text = section.body,
                                    color = RaqeemColors.TextSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 19.sp
                                )
                            }
                        }
                    }

                    // Close Button >= 48dp
                    Button(
                        onClick = {
                            haptics.perform(HapticKind.TICK)
                            onDismiss()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RaqeemColors.EmeraldGreen,
                            contentColor = RaqeemColors.BackgroundSlate
                        )
                    ) {
                        Text(
                            text = "إغلاق",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Confirmation dialog for destructive wiping of all local expenses and temporary voice audio cache.
 * Styled to match ConfirmActionDialog (24dp radius, CoralRose accent, 48dp touch targets).
 */
@Composable
fun ConfirmClearAllDataDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalRaqeemHaptics.current

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Dialog(
            onDismissRequest = {
                haptics.perform(HapticKind.TICK)
                onDismiss()
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = true
            )
        ) {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(RaqeemColors.SurfaceCard)
                        .border(1.dp, RaqeemColors.HairlineBorder, RoundedCornerShape(24.dp))
                        .padding(24.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(RaqeemColors.CoralRose.copy(alpha = 0.12f))
                                .border(1.dp, RaqeemColors.CoralRose.copy(alpha = 0.3f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            RaqeemIcons.Trash(size = 26.dp, tint = RaqeemColors.CoralRose)
                        }

                        Text(
                            text = "مسح جميع البيانات المحلية؟",
                            color = RaqeemColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )

                        Text(
                            text = "سيتم حذف جميع المصاريف والذمم المسجلة والملفات الصوتية المؤقتة من هذا الجهاز نهائياً ولا يمكن التراجع عن هذا الإجراء.",
                            color = RaqeemColors.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 20.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    haptics.perform(HapticKind.TICK)
                                    onDismiss()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, RaqeemColors.HairlineBorder),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = Color.Transparent,
                                    contentColor = RaqeemColors.TextSecondary
                                )
                            ) {
                                Text(
                                    text = "إلغاء",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Button(
                                onClick = {
                                    haptics.perform(HapticKind.HEAVY)
                                    onConfirm()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RaqeemColors.CoralRose,
                                    contentColor = RaqeemColors.BackgroundSlate
                                )
                            ) {
                                Text(
                                    text = "مسح الكل",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
