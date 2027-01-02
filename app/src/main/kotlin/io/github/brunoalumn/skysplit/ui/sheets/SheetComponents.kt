package io.github.brunoalumn.skysplit.ui.sheets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.ui.models.CloseGlyph
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.SkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.sheetSurface

/**
 * Shared calm minimalist bottom sheet container capped at 600.dp for foldables and tablets.
 * Uses elevated [sheetSurface] (`#0C0E11` in Dark) with a crisp 1.dp top rim hairline in Dark mode
 * so OLED sheets never dissolve into the pure-black scrim.
 */
@Composable
internal fun SkysplitBottomSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val sheetCornerRadius = 28.dp
    val sheetShape = RoundedCornerShape(topStart = sheetCornerRadius, topEnd = sheetCornerRadius)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = 600.dp,
        shape = sheetShape,
        containerColor = colors.sheetSurface,
        contentColor = colors.ink,
        scrimColor = Color.Black.copy(alpha = if (colors.isDark) 0.72f else 0.36f),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sheetShape)
                .then(
                    if (colors.isDark) {
                        Modifier.drawWithContent {
                            drawContent()
                            val strokePx = 1.dp.toPx()
                            val r = sheetCornerRadius.toPx().coerceAtMost(size.width / 2f)
                            val half = strokePx / 2f
                            val rimPath = Path().apply {
                                moveTo(half, r)
                                arcTo(
                                    rect = Rect(half, half, 2f * r - half, 2f * r - half),
                                    startAngleDegrees = 180f,
                                    sweepAngleDegrees = 90f,
                                    forceMoveTo = false,
                                )
                                lineTo(size.width - r, half)
                                arcTo(
                                    rect = Rect(size.width - 2f * r + half, half, size.width - half, 2f * r - half),
                                    startAngleDegrees = 270f,
                                    sweepAngleDegrees = 90f,
                                    forceMoveTo = false,
                                )
                            }
                            drawPath(
                                path = rimPath,
                                color = colors.hairline,
                                style = Stroke(width = strokePx),
                            )
                        }
                    } else {
                        Modifier
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 4.dp)
                    .size(width = 36.dp, height = 3.dp)
                    .clip(CircleShape)
                    .background(colors.strongLine),
            )
            content()
        }
    }
}

/**
 * Scrollable bottom sheet scaffold that pins [SheetHeader] directly beneath the drag handle with a
 * scroll-triggered hairline divider so scrolled content never collides with the drag handle or title.
 */
@Composable
internal fun SkysplitScrollableSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    bodySpacing: Dp = 16.dp,
    bottomPadding: Dp = 24.dp,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalSkysplitColors.current
    SkysplitBottomSheet(onDismiss = onDismiss) {
        SheetHeader(
            title = title,
            subtitle = subtitle,
            onDismiss = onDismiss,
            modifier = Modifier.padding(start = 24.dp, end = 16.dp, top = 2.dp, bottom = 6.dp),
        )
        HorizontalDivider(
            thickness = 1.dp,
            color = colors.hairline,
            modifier = Modifier.graphicsLayer {
                alpha = (scrollState.value / 16f).coerceIn(0f, 1f)
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(bodySpacing),
            content = content,
        )
    }
}

@Composable
internal fun SheetHeader(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val colors = LocalSkysplitColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
            }
        }
        val closeGlyphScale = ((LocalDensity.current.fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDismiss)
                .semantics { contentDescription = "Close $title" },
            contentAlignment = Alignment.Center,
        ) {
            CloseGlyph(
                color = colors.softInk,
                size = (18f + 6f * closeGlyphScale).dp,
            )
        }
    }
}

@Composable
internal fun SheetSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
        color = colors.softInk,
        modifier = modifier.semantics { heading() },
    )
}

/**
 * Custom monochrome minimalist toggle switch with a guaranteed 48dp accessible hit area.
 * Pass `onCheckedChange = null` when embedded inside a parent row that already owns [toggleable].
 */
@Composable
internal fun MinimalSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val trackColor by animateColorAsState(
        targetValue = if (checked) colors.ink else colors.wash,
        animationSpec = tween(durationMillis = 160),
        label = "minimalSwitchTrack",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) colors.paper else colors.softInk,
        animationSpec = tween(durationMillis = 160),
        label = "minimalSwitchThumb",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 2.dp,
        animationSpec = tween(durationMillis = 160),
        label = "minimalSwitchOffset",
    )

    val interactiveMod = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .then(interactiveMod),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(44.dp)
                .height(26.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(
                    width = 1.dp,
                    color = if (checked) colors.ink else colors.strongLine,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    }
}

internal enum class SegmentedStripLayoutMode {
    SINGLE_ROW,
    TWO_COLUMN_GRID,
    SINGLE_COLUMN_STACK,
}

/**
 * Pure responsive layout resolver for [MinimalSegmentedStrip] that prevents mid-word wrapping
 * and cramped cells across 320–701dp widths and 1.0x–2.0x font scales while preserving exact
 * single-row geometry at 1.0x.
 */
internal fun resolveSegmentedStripLayout(
    optionLabels: List<String>,
    maxWidthDp: Float,
    fontScale: Float,
): SegmentedStripLayoutMode {
    if (optionLabels.size <= 1) return SegmentedStripLayoutMode.SINGLE_ROW
    val safeScale = fontScale.coerceIn(1f, 2.5f)
    val safeWidth = maxWidthDp.coerceAtLeast(120f)
    val maxChars = optionLabels.maxOfOrNull { it.length } ?: 1
    val estimatedLongestLabelDp = (maxChars * 8.2f * safeScale) + 20f
    val minPerOptionDp = maxOf(68f * safeScale, estimatedLongestLabelDp)

    val perRowCellWidth = safeWidth / optionLabels.size
    if (perRowCellWidth >= minPerOptionDp) {
        return SegmentedStripLayoutMode.SINGLE_ROW
    }
    if (optionLabels.size == 2) {
        val halfWidth = (safeWidth - 9f) / 2f
        return if (halfWidth < estimatedLongestLabelDp * 0.92f) {
            SegmentedStripLayoutMode.SINGLE_COLUMN_STACK
        } else {
            SegmentedStripLayoutMode.SINGLE_ROW
        }
    }
    val twoColCellWidth = (safeWidth - 9f) / 2f
    val pairedMaxChars = optionLabels.chunked(2)
        .filter { it.size == 2 }
        .flatten()
        .maxOfOrNull { it.length } ?: maxChars
    val pairedEstimatedDp = (pairedMaxChars * 8.2f * safeScale) + 20f
    return if (twoColCellWidth < pairedEstimatedDp * 0.88f) {
        SegmentedStripLayoutMode.SINGLE_COLUMN_STACK
    } else {
        SegmentedStripLayoutMode.TWO_COLUMN_GRID
    }
}

/**
 * Returns true when modal sheet accessory controls (e.g. Copy IP, Copy URL, Ping/Remove, Clear)
 * should stack vertically beneath their text column to prevent squished copy or clipped hostnames.
 */
internal fun shouldStackSheetAccessory(
    fontScale: Float,
    availableWidthDp: Float = 411f,
): Boolean = fontScale >= 1.5f || availableWidthDp < 340f

/** In the dark, wash is all but the colour of a sheet: a track in it would leave the unselected words floating. */
internal val SkysplitColors.segmentTrack: Color
    get() = if (isDark) strongWash else wash

internal val DarkSegmentThumb = Color(0xFF34383E)

/**
 * Calm minimalist segmented word strip with a 38dp visual track inside a >= 48dp touch row.
 * Uses a crisp elevated thumb instead of heavy solid-black blocks.
 * Automatically wraps 3+ options into a clean 2-column grid (or single-column stack on extreme
 * narrow widths + large font scales) so labels never wrap mid-word.
 */
@Composable
internal fun <T> MinimalSegmentedStrip(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val track = colors.segmentTrack
    val activeThumbBg = if (colors.isDark) DarkSegmentThumb else colors.paper
    val activeThumbBorder = if (colors.isDark) Color.Transparent else colors.hairline

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val layoutMode = resolveSegmentedStripLayout(
            optionLabels = options.map { it.second },
            maxWidthDp = maxWidth.value,
            fontScale = density.fontScale,
        )

        if (layoutMode == SegmentedStripLayoutMode.TWO_COLUMN_GRID ||
            layoutMode == SegmentedStripLayoutMode.SINGLE_COLUMN_STACK
        ) {
            val chunkSize = if (layoutMode == SegmentedStripLayoutMode.SINGLE_COLUMN_STACK) 1 else 2
            // Borderless tonal track so active thumb never sits as a box-inside-box double border
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (enabled) 1f else 0.45f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(track)
                    .padding(3.dp)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                options.chunked(chunkSize).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        rowItems.forEach { (value, label) ->
                            val isSelected = value == selected
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .sizeIn(minHeight = 48.dp)
                                    .semantics { this.selected = isSelected }
                                    .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(value) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 34.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (isSelected) activeThumbBg else Color.Transparent)
                                        .then(
                                            if (isSelected) {
                                                Modifier.border(0.5.dp, activeThumbBorder, RoundedCornerShape(9.dp))
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = if (isSelected) colors.ink else colors.softInk,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val isLargeFont = density.fontScale >= 1.3f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (enabled) 1f else 0.45f),
                contentAlignment = Alignment.Center,
            ) {
                // Borderless tonal segmented track centered behind >= 48dp accessible touch targets;
                // expands cleanly with taller thumbs at large font scales so thumbs never protrude.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(vertical = if (isLargeFont) 0.dp else 5.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(track),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 3.dp)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    options.forEach { (value, label) ->
                        val isSelected = value == selected
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .sizeIn(minHeight = 48.dp)
                                .semantics { this.selected = isSelected }
                                .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(value) }
                                .padding(vertical = if (isLargeFont) 3.dp else 0.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (isSelected) activeThumbBg else Color.Transparent)
                                    .then(
                                        if (isSelected) {
                                            Modifier.border(0.5.dp, activeThumbBorder, RoundedCornerShape(9.dp))
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = if (isSelected) colors.ink else colors.softInk,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tells text typed in a field from text its owner sets. What was typed comes back from the owner a frame later, when more
 * may have been typed already: taking that for a change would delete the newest letters.
 */
internal class TextEcho(private var latest: String) {
    private val awaited = ArrayDeque<String>()

    /** Whether the text of the field is news for its owner. */
    fun isTyped(text: String): Boolean {
        if (text == latest) return false
        latest = text
        awaited.addLast(text)
        if (awaited.size > MAX_AWAITED) awaited.removeFirst()
        return true
    }

    /** Whether the value of the owner is news for the field. */
    fun isFromOutside(value: String): Boolean {
        if (value == latest) {
            awaited.clear()
            return false
        }
        val index = awaited.indexOf(value)
        if (index >= 0) {
            repeat(index + 1) { awaited.removeFirst() }
            return false
        }
        awaited.clear()
        latest = value
        return true
    }

    private companion object {
        /** More than can be typed before the owner answers. */
        const val MAX_AWAITED = 64
    }
}

@Composable
internal fun MinimalTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    accessibilityLabel: String = placeholder,
    singleLine: Boolean = true,
    isSecret: Boolean = false,
    revealSecret: Boolean = false,
    borderless: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSkysplitColors.current
    val textFieldState = rememberTextFieldState(initialText = value)
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val latestOnValueChange by rememberUpdatedState(onValueChange)

    val echo = remember { TextEcho(value) }

    LaunchedEffect(value) {
        if (echo.isFromOutside(value) && textFieldState.text.toString() != value) {
            textFieldState.setTextAndPlaceCursorAtEnd(value)
        }
    }

    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { current ->
            if (echo.isTyped(current)) {
                latestOnValueChange(current)
            }
        }
    }

    val shape = RoundedCornerShape(if (borderless) 12.dp else 14.dp)
    val targetBg = when {
        borderless && isFocused -> if (colors.isDark) Color(0xFF22262C) else colors.strongWash
        colors.isDark -> colors.strongWash
        else -> colors.wash
    }
    val fieldBg by animateColorAsState(
        targetValue = targetBg,
        animationSpec = tween(durationMillis = 140),
        label = "minimalFieldBg",
    )
    val targetBorder = when {
        borderless && !isFocused -> Color.Transparent
        borderless && isFocused -> colors.strongLine.copy(alpha = if (colors.isDark) 0.72f else 0.55f)
        colors.isDark -> colors.strongLine.copy(alpha = 0.65f)
        else -> colors.hairline
    }
    val fieldBorder by animateColorAsState(
        targetValue = targetBorder,
        animationSpec = tween(durationMillis = 140),
        label = "minimalFieldBorder",
    )
    val leadingTint by animateColorAsState(
        targetValue = if (isFocused) colors.ink else colors.softInk,
        animationSpec = tween(durationMillis = 140),
        label = "minimalFieldLeadingTint",
    )

    val density = LocalDensity.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 48.dp)
            .clip(shape)
            .background(fieldBg)
            .then(
                if (fieldBorder != Color.Transparent) {
                    Modifier.border(1.dp, fieldBorder, shape)
                } else {
                    Modifier
                },
            )
            .padding(start = 14.dp, end = if (trailing != null) 4.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (density.fontScale >= 1.5f) 12.dp else 10.dp),
    ) {
        if (leading != null) {
            CompositionLocalProvider(LocalContentColor provides leadingTint) {
                leading()
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (textFieldState.text.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.softInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (isSecret) {
                BasicSecureTextField(
                    state = textFieldState,
                    textObfuscationMode = if (revealSecret) {
                        TextObfuscationMode.Visible
                    } else {
                        TextObfuscationMode.Hidden
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.ink),
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = keyboardOptions,
                    onKeyboardAction = onKeyboardAction,
                    interactionSource = interactionSource,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = accessibilityLabel },
                )
            } else {
                BasicTextField(
                    state = textFieldState,
                    lineLimits = if (singleLine) {
                        TextFieldLineLimits.SingleLine
                    } else {
                        TextFieldLineLimits.Default
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.ink),
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = keyboardOptions,
                    onKeyboardAction = onKeyboardAction,
                    interactionSource = interactionSource,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = accessibilityLabel },
                )
            }
        }
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
internal fun MinimalOutlineButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val buttonShape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(buttonShape)
            .border(1.dp, colors.strongLine, buttonShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = colors.ink,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun MinimalPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val buttonShape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(buttonShape)
            .background(colors.ink)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = colors.paper,
            textAlign = TextAlign.Center,
        )
    }
}
