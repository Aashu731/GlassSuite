package com.glasssuite.xposed.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure Material 3 / Material You UI building blocks for GlassSuite.
 */
internal val LocalRowInteraction = staticCompositionLocalOf<MutableInteractionSource?> { null }

/**
 * Native Compose Canvas brand icon (immune to XML `<layer-list>` `painterResource` crashes).
 */
@Composable
internal fun GlassSuiteLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF0F172A), Color(0xFF1E3A8A), Color(0xFF0D9488)),
                start = Offset.Zero,
                end = Offset(w, h),
            ),
        )
        drawCircle(
            color = Color(0x3338BDF8),
            radius = w * 0.28f,
            center = Offset(w * 0.76f, h * 0.24f),
        )
        drawCircle(
            color = Color(0x26F43F5E),
            radius = w * 0.25f,
            center = Offset(w * 0.24f, h * 0.78f),
        )

        val capW = w * 0.58f
        val capH = h * 0.25f
        val capLeft = (w - capW) / 2f
        val capTop = (h - capH) / 2f
        val capRadius = CornerRadius(capH / 2f, capH / 2f)

        drawRoundRect(
            color = Color(0x40FFFFFF),
            topLeft = Offset(capLeft, capTop),
            size = Size(capW, capH),
            cornerRadius = capRadius,
        )
        drawRoundRect(
            color = Color(0xCCFFFFFF),
            topLeft = Offset(capLeft, capTop),
            size = Size(capW, capH),
            cornerRadius = capRadius,
            style = Stroke(width = w * 0.022f),
        )

        val inset = capH * 0.16f
        val pillH = capH - inset * 2f
        val pillW = capW * 0.52f
        drawRoundRect(
            color = Color(0xEBFFFFFF),
            topLeft = Offset(capLeft + inset, capTop + inset),
            size = Size(pillW, pillH),
            cornerRadius = CornerRadius(pillH / 2f, pillH / 2f),
        )
        drawCircle(
            color = Color(0xCCFFFFFF),
            radius = pillH * 0.24f,
            center = Offset(capLeft + capW * 0.77f, h / 2f),
        )
    }
}

@Composable
internal fun GlassSuiteScaffold(
    title: String,
    subtitle: String? = null,
    showBrandHeader: Boolean = false,
    onBack: (() -> Unit)? = null,
    pinnedHeader: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val scroll = if (showBrandHeader) {
        TopAppBarDefaults.pinnedScrollBehavior()
    } else {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    }
    val listContent: LazyListScope.() -> Unit = if (!showBrandHeader) {
        content
    } else {
        {
            item(key = "brand_header") { BrandHeader(title, subtitle) }
            content()
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            val navIcon: @Composable () -> Unit = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            }
            if (showBrandHeader) {
                TopAppBar(title = {}, navigationIcon = navIcon, scrollBehavior = scroll)
            } else {
                LargeFlexibleTopAppBar(
                    title = { Text(title, fontWeight = FontWeight.SemiBold) },
                    subtitle = subtitle?.let { { Text(it) } },
                    navigationIcon = navIcon,
                    scrollBehavior = scroll,
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            pinnedHeader?.invoke()
            LazyColumn(
                modifier = Modifier.fillMaxHeight(),
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = padding.calculateBottomPadding() + 32.dp,
                ),
                content = listContent,
            )
        }
    }
}

@Composable
private fun BrandHeader(title: String, subtitle: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = 4.dp, bottom = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassSuiteLogo(
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)),
        )
        Spacer(Modifier.size(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal class GroupScope {
    val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) {
        rows += content
    }
}

internal fun LazyListScope.m3Group(title: String?, key: Any, build: GroupScope.() -> Unit) {
    val rows = GroupScope().apply(build).rows
    item(key = key) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 6.dp),
                )
            }
            rows.forEachIndexed { idx, rowContent ->
                MorphingSurfaceRow(idx, rows.size, rowContent)
            }
        }
    }
}

@Composable
internal fun MorphingSurfaceRow(index: Int, count: Int, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val outer = 24.dp
    val inner = 6.dp
    val pill = 28.dp
    val top by animateDpAsState(if (pressed) pill else if (index == 0) outer else inner, spec, label = "rowTop")
    val bottom by animateDpAsState(if (pressed) pill else if (index == count - 1) outer else inner, spec, label = "rowBottom")
    Surface(
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        CompositionLocalProvider(LocalRowInteraction provides source, content = content)
    }
}

@Composable
internal fun Modifier.rowClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = LocalRowInteraction.current
    return if (source != null) {
        clickable(interactionSource = source, indication = ripple(), enabled = enabled, onClick = onClick)
    } else {
        clickable(enabled = enabled, onClick = onClick)
    }
}

@Composable
internal fun TonalLeadingIcon(
    icon: ImageVector,
    shape: Shape = MaterialShapes.Cookie6Sided.toShape(),
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(
        shape = shape,
        color = containerColor,
        modifier = Modifier.size(42.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = contentColor)
        }
    }
}

@Composable
internal fun M3IconSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        thumbContent = {
            Icon(
                imageVector = if (checked) Icons.Rounded.Check else Icons.Rounded.Close,
                contentDescription = null,
                modifier = Modifier.size(SwitchDefaults.IconSize),
            )
        },
    )
}

@Composable
internal fun M3SwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = icon?.let { { TonalLeadingIcon(it) } },
        trailingContent = { M3IconSwitch(checked, onChange, enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.38f)
            .rowClickable(enabled = enabled) { onChange(!checked) },
    )
}

@Composable
internal fun M3ArrowRow(
    title: String,
    summary: String?,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = summary?.let { { Text(it) } },
        leadingContent = icon?.let { { TonalLeadingIcon(it) } },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.rowClickable(onClick = onClick),
    )
}

@Composable
internal fun M3SliderRow(
    title: String,
    summary: String?,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    canReset: Boolean,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    onReset: () -> Unit,
) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (summary != null) {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                valueText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = value,
                onValueChange = onChange,
                onValueChangeFinished = onFinished,
                valueRange = range,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onReset, enabled = canReset) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset")
            }
        }
    }
}

@Composable
internal fun M3DropdownRow(
    title: String,
    summary: String?,
    items: List<String>,
    selected: Int,
    enabled: Boolean = true,
    onSelect: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(if (summary != null) "${items[selected]} · $summary" else items[selected]) },
        trailingContent = { Icon(Icons.Rounded.ArrowDropDown, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.38f)
            .rowClickable(enabled = enabled) { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items.forEachIndexed { idx, label ->
                        val top = if (idx == 0) 20.dp else 6.dp
                        val bottom = if (idx == items.lastIndex) 20.dp else 6.dp
                        val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
                        val isSel = idx == selected
                        Surface(
                            shape = shape,
                            color = if (isSel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (isSel) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(selected = isSel, role = Role.RadioButton) {
                                    open = false
                                    onSelect(idx)
                                },
                        ) {
                            Row(
                                Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (isSel) Icon(Icons.Rounded.Check, contentDescription = null)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        )
    }
}

@Composable
internal fun M3SegmentedRow(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier) {
        options.forEachIndexed { idx, label ->
            SegmentedButton(
                selected = idx == selected,
                onClick = { onSelect(idx) },
                shape = SegmentedButtonDefaults.itemShape(index = idx, count = options.size),
            ) {
                Text(label)
            }
        }
    }
}

@Composable
internal fun ColorSwatches(selected: Int, onSelect: (Int) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SwatchItem(color = null, selected = selected == 0) { onSelect(0) }
        Appearance.SWATCHES.forEach { c ->
            SwatchItem(color = Color(c), selected = selected == c) { onSelect(c) }
        }
    }
}

@Composable
private fun SwatchItem(color: Color?, selected: Boolean, onClick: () -> Unit) {
    val shape = if (selected) MaterialShapes.Cookie9Sided.toShape() else CircleShape
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.12f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "swatchScale",
    )
    Box(
        modifier = Modifier
            .size(40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(color ?: MaterialTheme.colorScheme.secondaryContainer)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                shape = shape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (color == null) {
            Text("A", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSecondaryContainer)
        } else if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White)
        }
    }
}

@Composable
internal fun M3ConfirmDialog(
    show: Boolean,
    title: String,
    message: String,
    confirmText: String,
    dismissText: String,
    destructive: Boolean = false,
    icon: (@Composable () -> Unit)? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!show) return
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { Text(message) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissText) }
        },
    )
}
