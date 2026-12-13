package org.mohtech.app.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import org.mohtech.app.core.theme.LocalReduceMotion
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.mohtech.app.core.theme.RaqeemColors

data class TickerCharSlot(
    val char: Char,
    val reverseIndex: Int
)

fun formatTickerAmount(value: Double, currency: String? = null): String =
    formatCurrencyAmount(value, currency)

fun buildTickerCharSlots(formatted: String): List<TickerCharSlot> =
    formatted.mapIndexed { index, ch ->
        TickerCharSlot(
            char = ch,
            reverseIndex = formatted.length - 1 - index
        )
    }

/**
 * RollingNumberTicker:
 * Non-overshooting per-digit vertical rolling number ticker for fintech metrics.
 *
 * Rules (Axis D1 / R5 / R6):
 * - Duration: ~300ms.
 * - Easing: FastOutSlowInEasing strictly (no EaseOutBack so numbers never bounce/overshoot).
 * - Directional: Slides up on increase, slides down on decrease.
 * - Multi-character digits render strictly LTR inside ambient RTL layout, with clipToBounds()
 *   and LocalTextStyle.current.merge(...) preserving Cairo fontFamily.
 */
@Composable
fun RollingNumberTicker(
    value: Double,
    currency: String? = null,
    color: Color = RaqeemColors.TextPrimary,
    fontSize: Int = 32,
    fontWeight: FontWeight = FontWeight.SemiBold,
    modifier: Modifier = Modifier,
    showCurrencySymbol: Boolean = true
) {
    val reduceMotion = LocalReduceMotion.current
    var previousValue by remember { mutableDoubleStateOf(value) }
    val isIncrease = value >= previousValue
    val latestIsIncrease by rememberUpdatedState(isIncrease)
    SideEffect {
        previousValue = value
    }

    val formatted = formatTickerAmount(value, currency)
    val slots = buildTickerCharSlots(formatted)

    val baseStyle = LocalTextStyle.current
    val numberStyle = baseStyle.merge(
        TextStyle(
            color = color,
            fontSize = fontSize.sp,
            fontWeight = fontWeight
        )
    )
    val currencyStyle = baseStyle.merge(
        TextStyle(
            color = RaqeemColors.EmeraldGreen,
            fontSize = (fontSize / 2).coerceAtLeast(13).sp,
            fontWeight = FontWeight.Medium
        )
    )

    val a11yDescription = if (showCurrencySymbol && !currency.isNullOrBlank()) "$formatted $currency" else formatted

    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = a11yDescription
        },
        verticalAlignment = Alignment.Bottom
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.clipToBounds(),
                verticalAlignment = Alignment.Bottom
            ) {
                slots.forEach { slot ->
                    key(slot.reverseIndex) {
                        AnimatedContent(
                            targetState = slot.char,
                            modifier = Modifier.clipToBounds(),
                            transitionSpec = {
                                if (reduceMotion) {
                                    EnterTransition.None.togetherWith(ExitTransition.None)
                                } else if (latestIsIncrease) {
                                    (slideInVertically(animationSpec = tween(300, easing = FastOutSlowInEasing)) { height -> height } +
                                        fadeIn(animationSpec = tween(200)))
                                        .togetherWith(
                                            slideOutVertically(animationSpec = tween(300, easing = FastOutSlowInEasing)) { height -> -height } +
                                                fadeOut(animationSpec = tween(150))
                                        )
                                } else {
                                    (slideInVertically(animationSpec = tween(300, easing = FastOutSlowInEasing)) { height -> -height } +
                                        fadeIn(animationSpec = tween(200)))
                                        .togetherWith(
                                            slideOutVertically(animationSpec = tween(300, easing = FastOutSlowInEasing)) { height -> height } +
                                                fadeOut(animationSpec = tween(150))
                                        )
                                }
                            },
                            label = "rollingDigitSlot"
                        ) { ch ->
                            Text(
                                text = ch.toString(),
                                style = numberStyle,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        if (showCurrencySymbol && !currency.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = currency,
                style = currencyStyle,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

