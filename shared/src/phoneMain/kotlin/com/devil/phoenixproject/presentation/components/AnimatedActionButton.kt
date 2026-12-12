package com.devil.phoenixproject.presentation.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.devil.phoenixproject.presentation.util.LocalPlatformAccessibilitySettings
import com.devil.phoenixproject.presentation.util.LocalWindowSizeClass
import com.devil.phoenixproject.presentation.util.WindowWidthSizeClass
import com.devil.phoenixproject.presentation.util.isCompactAccessibilityLayout

/**
 * Icon animation types for AnimatedActionButton.
 *
 * Home actions intentionally use press-only feedback so labels remain readable.
 */
enum class IconAnimation {
    NONE,
    PULSE,
    ROTATE,
    TILT,
    FIRE,
}

/** Standard height of a Home-style action button for the current window and text settings. */
@Composable
internal fun phoenixActionHeight(isPrimary: Boolean): Dp {
    if (isCompactAccessibilityLayout()) return 72.dp
    return when (LocalWindowSizeClass.current.widthSizeClass) {
        WindowWidthSizeClass.Expanded -> if (isPrimary) 64.dp else 56.dp
        WindowWidthSizeClass.Medium -> if (isPrimary) 60.dp else 52.dp
        WindowWidthSizeClass.Compact -> if (isPrimary) 56.dp else 48.dp
    }
}

/**
 * Theme-aware home action button with merged accessibility semantics.
 */
@Composable
fun AnimatedActionButton(
    label: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    isPrimary: Boolean,
    isFireButton: Boolean = false,
    iconAnimation: IconAnimation = IconAnimation.NONE,
    modifier: Modifier = Modifier,
    contentDescription: String = label,
    supportingText: String? = null,
    heightOverride: Dp? = null,
    allowTwoLineLabel: Boolean = false,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val indication = LocalIndication.current
    val reduceMotion = LocalPlatformAccessibilitySettings.current.reduceMotion

    val defaultHeight = phoenixActionHeight(isPrimary)
    val buttonHeight = heightOverride ?: defaultHeight
    val shape = if (isPrimary || isFireButton) PhoenixPrimaryActionShape else PhoenixActionShape
    val semanticContentDescription = remember(contentDescription, supportingText) {
        listOfNotNull(
            contentDescription,
            supportingText?.takeIf { it.isNotBlank() },
        ).joinToString(", ")
    }

    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed && !reduceMotion) 0.97f else 1f,
        animationSpec = if (reduceMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            )
        },
        label = "homeActionPressScale",
    )
    val iconRotation by animateFloatAsState(
        targetValue = when {
            !enabled || !isPressed || reduceMotion -> 0f
            iconAnimation == IconAnimation.ROTATE -> 18f
            iconAnimation == IconAnimation.TILT -> -8f
            else -> 0f
        },
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMedium),
        label = "homeActionIconRotation",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (enabled && isPressed && !reduceMotion && (iconAnimation == IconAnimation.PULSE || iconAnimation == IconAnimation.FIRE || isFireButton)) {
            0.94f
        } else {
            1f
        },
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMedium),
        label = "homeActionIconScale",
    )

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        isFireButton -> MaterialTheme.colorScheme.primary
        isPrimary -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
        isFireButton -> MaterialTheme.colorScheme.onPrimary
        isPrimary -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = buttonHeight)
            .scale(scale)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = indication,
                role = Role.Button,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                this.contentDescription = semanticContentDescription
                role = Role.Button
                if (!enabled) {
                    disabled()
                } else {
                    this.onClick(label = semanticContentDescription) {
                        onClick()
                        true
                    }
                }
            },
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = buttonHeight)
                .padding(horizontal = if (isPrimary) 18.dp else 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier
                            .size(if (isPrimary) 28.dp else 22.dp)
                            .graphicsLayer { rotationZ = iconRotation }
                            .scale(iconScale),
                        tint = contentColor,
                    )
                    Spacer(Modifier.width(if (isPrimary) 10.dp else 8.dp))
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = label,
                        style = if (isPrimary) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
                        fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = if (allowTwoLineLabel) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (supportingText != null) {
                        Text(
                            text = supportingText,
                            style = MaterialTheme.typography.labelMedium,
                            color = contentColor.copy(alpha = if (enabled) 0.9f else 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
