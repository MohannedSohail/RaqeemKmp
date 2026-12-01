package org.mohtech.app.feature.dashboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.mohtech.app.core.haptics.HapticKind
import org.mohtech.app.core.haptics.LocalRaqeemHaptics
import org.mohtech.app.core.theme.RaqeemColors
import org.mohtech.app.core.ui.formatCurrencyAmount

/**
 * BudgetEditorDialog:
 * Calm fintech dialog to configure or update weekly budget.
 * Features large numerical display, currency indicator, quick preset chips, and instant MVI persistence.
 */
@Composable
fun BudgetEditorDialog(
    currentBudget: Double,
    currency: String,
    onSave: (Double) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalRaqeemHaptics.current
    val initialText = if (currentBudget > 0.0) {
        formatCurrencyAmount(currentBudget, currency)
    } else ""

    var inputBudget by remember { mutableStateOf(initialText) }

    val presetValues = listOf(500.0, 1000.0, 2500.0, 5000.0)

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
                    Text(
                        text = "الميزانية الأسبوعية",
                        color = RaqeemColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    Text(
                        text = "حدد سقف الإنفاق الأسبوعي لمتابعة وتيرة المصروفات وتجنب التجاوز.",
                        color = RaqeemColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    // Large Numeric Display Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(RaqeemColors.SurfaceElevated)
                            .border(1.dp, RaqeemColors.HairlineBorder, RoundedCornerShape(16.dp))
                            .padding(vertical = 16.dp, horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        BasicTextField(
                            value = inputBudget,
                            onValueChange = { newVal ->
                                val clean = newVal.filter { it in '0'..'9' || it == '.' }
                                inputBudget = clean
                            },
                            textStyle = LocalTextStyle.current.merge(
                                TextStyle(
                                    color = RaqeemColors.TextPrimary,
                                    fontSize = 32.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                            ),
                            cursorBrush = SolidColor(RaqeemColors.EmeraldGreen),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.widthIn(min = 100.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = currency,
                            color = RaqeemColors.EmeraldGreen,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    // Preset Chips
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presetValues.forEach { preset ->
                            val presetInt = preset.toInt()
                            val isSelected = inputBudget == "$presetInt"
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) RaqeemColors.SurfaceElevated else Color.Transparent)
                                    .border(
                                        1.dp,
                                        if (isSelected) RaqeemColors.EmeraldGreen else RaqeemColors.HairlineBorder,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable {
                                        haptics.perform(HapticKind.TICK)
                                        inputBudget = "$presetInt"
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "$presetInt",
                                    color = if (isSelected) RaqeemColors.EmeraldGreen else RaqeemColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, RaqeemColors.HairlineBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = Color.Transparent,
                                contentColor = RaqeemColors.TextSecondary
                            )
                        ) {
                            Text(text = "إلغاء", fontSize = 14.sp)
                        }

                        Button(
                            onClick = {
                                val amount = inputBudget.toDoubleOrNull() ?: 0.0
                                haptics.perform(HapticKind.CONFIRM)
                                onSave(amount)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = RaqeemColors.EmeraldGreen,
                                contentColor = RaqeemColors.BackgroundSlate
                            )
                        ) {
                            Text(text = "حفظ", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

