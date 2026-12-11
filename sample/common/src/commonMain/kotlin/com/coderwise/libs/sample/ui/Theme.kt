package com.coderwise.libs.sample.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import androidx.compose.ui.unit.Dp

/**
 * The sample's look: the baseline purple the app icon uses, with the icon's amber as the accent.
 * Colours and shapes only — no fonts or resources, so a copied example brings nothing with it.
 */
internal val Purple = Color(0xFF6750A4)
internal val PurpleDeep = Color(0xFF2E1A5E)
internal val Amber = Color(0xFFFFB300)

private val SampleColors = lightColorScheme(
    primary = Purple,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEADDFF),
    onPrimaryContainer = Color(0xFF21005D),
    tertiary = Amber,
    secondaryContainer = Color(0xFFEADDFF),
    onSecondaryContainer = Color(0xFF21005D),
    background = Color(0xFFFBF8FF),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1ECF7),
    onSurfaceVariant = Color(0xFF4A4458)
)

private val SampleShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

@Composable
internal fun SampleTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = SampleColors, shapes = SampleShapes, content = content)
}

/** A floating, softly raised plate for controls that sit over a map. */
internal fun Modifier.floating(corner: Dp = 14.dp): Modifier {
    val shape = RoundedCornerShape(corner)
    return this
        .shadow(6.dp, shape, ambientColor = Color(0x33000000), spotColor = Color(0x44000000))
        .clip(shape)
}

/** The gallery's hero backdrop and card banners: a stylised map made of a few strokes. */
@Composable
internal fun MapBanner(
    modifier: Modifier = Modifier,
    from: Color = Purple,
    to: Color = PurpleDeep,
    seed: Int = 0,
    content: @Composable BoxScope.() -> Unit = {}
) {
    Box(modifier.background(Brush.linearGradient(listOf(from, to)))) {
        Canvas(Modifier.fillMaxSize()) { drawMapStrokes(seed) }
        content()
    }
}

private fun DrawScope.drawMapStrokes(seed: Int) {
    val w = size.width
    val h = size.height
    val faint = Color.White.copy(alpha = 0.07f)
    val line = 1.dp.toPx()
    // A tile grid, because that is what a map engine is made of.
    val step = 56.dp.toPx()
    var x = (seed * 17 % 56).dp.toPx()
    while (x < w) {
        drawLine(faint, Offset(x, 0f), Offset(x, h), line)
        x += step
    }
    var y = 0f
    while (y < h) {
        drawLine(faint, Offset(0f, y), Offset(w, y), line)
        y += step
    }
    // Two roads and a river, curving through it.
    fun curve(startY: Float, bend: Float, color: Color, width: Float) {
        val path = Path().apply {
            moveTo(-20f, h * startY)
            cubicTo(w * 0.3f, h * (startY - bend), w * 0.6f, h * (startY + bend), w + 20f, h * (startY + bend * 0.4f))
        }
        drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))
    }
    val s = if (seed % 2 == 0) 1f else -1f
    curve(0.65f, 0.25f * s, Color.White.copy(alpha = 0.10f), 14.dp.toPx())
    curve(0.35f, -0.30f * s, Color.White.copy(alpha = 0.14f), 3.dp.toPx())
    curve(0.82f, 0.10f * s, Amber.copy(alpha = 0.55f), 3.dp.toPx())
    drawCircle(Amber, 5.dp.toPx(), Offset(w * (0.62f + 0.05f * s), h * 0.5f))
    drawCircle(Amber.copy(alpha = 0.25f), 14.dp.toPx(), Offset(w * (0.62f + 0.05f * s), h * 0.5f))
}

/** A filter chip with a solid plate, so that it reads over any map. */
@Composable
internal fun MapChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surface,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            labelColor = MaterialTheme.colorScheme.onSurface,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        elevation = FilterChipDefaults.filterChipElevation(elevation = 4.dp),
        border = null
    )
}
