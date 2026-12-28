package com.nexo.binance.feature.settings.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.binance.core.designsystem.theme.BotColors
import com.nexo.binance.core.designsystem.theme.MonoFontFamily
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun SettingsDropdownBox(
    selectedLabel: String,
    options: List<Pair<String, String>>,
    testTag: String? = null,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(10.dp))
                .clickable { expanded = true }
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = selectedLabel,
                fontSize = 12.sp,
                fontFamily = MonoFontFamily,
                color = BotColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = BotColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = BotColors.SurfaceElevated
        ) {
            options.forEach { (value, display) ->
                DropdownMenuItem(
                    text = {
                        Text(
                            display,
                            color = BotColors.TextPrimary,
                            fontSize = 13.sp,
                            fontFamily = MonoFontFamily
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    }
                )
            }
        }
    }
}

@Composable
internal fun SettingsStepperRow(
    icon: ImageVector,
    iconTint: Color,
    label: String,
    value: String,
    step: BigDecimal,
    min: BigDecimal,
    max: BigDecimal,
    onValueChange: (String) -> Unit
) {
    fun bump(delta: BigDecimal) {
        val current = value.trim().toBigDecimalOrNull() ?: min
        val next = (current + delta).coerceIn(min, max).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
        onValueChange(next.toPlainString())
    }

    SettingsRowFrame(icon = icon, iconTint = iconTint, label = label) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(10.dp))
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                textStyle = MaterialTheme.typography.labelMedium.copy(
                    color = BotColors.TextPrimary,
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp
                ),
                cursorBrush = SolidColor(BotColors.Accent),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(width = 26.dp, height = 18.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { bump(step) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.KeyboardArrowUp,
                        contentDescription = "Increase $label",
                        tint = BotColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(width = 26.dp, height = 18.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { bump(step.negate()) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Decrease $label",
                        tint = BotColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsInlineInputRow(
    icon: ImageVector,
    iconTint: Color,
    label: String,
    value: String,
    placeholder: String = "",
    isSecret: Boolean = false,
    onValueChange: (String) -> Unit
) {
    var revealed by remember { mutableStateOf(!isSecret) }

    SettingsRowFrame(icon = icon, iconTint = iconTint, label = label) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(BotColors.SurfaceTerminal)
                .border(1.dp, BotColors.Border, RoundedCornerShape(10.dp))
                .padding(start = 12.dp, end = if (isSecret) 0.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 11.sp,
                        color = BotColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    visualTransformation = if (isSecret && !revealed) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    textStyle = MaterialTheme.typography.labelMedium.copy(
                        color = BotColors.TextPrimary,
                        fontFamily = MonoFontFamily,
                        fontSize = 12.sp
                    ),
                    cursorBrush = SolidColor(BotColors.Profit),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (isSecret) {
                IconButton(onClick = { revealed = !revealed }) {
                    Icon(
                        imageVector = if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = "Toggle visibility",
                        tint = BotColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
