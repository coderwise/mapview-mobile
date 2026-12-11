package com.coderwise.libs.sample.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay

/**
 * A gallery of the map libraries in this repo, running on every supported platform. Each entry is a
 * small screen exercising one module through its public API, meant to be read as much as run.
 *
 * The shell is deliberately plain: a list, a detail screen, and one back affordance, with only
 * navigation3's NavDisplay, no DI container, and no resources — so that what a reader has to
 * understand to copy an example is the library it demonstrates, and nothing else.
 */
@Composable
fun SampleApp() {
    SampleTheme {
        val examples = remember { sampleExamples() }
        // The back stack is the gallery, then at most one example (keyed by its title).
        val backStack = remember { mutableStateListOf<Any>(GalleryKey) }
        // Hoisted above the NavDisplay, so coming back from an example lands where the reader
        // left the list rather than at the top of it.
        val galleryState = rememberLazyGridState()

        // NavDisplay takes the system back gesture itself.
        NavDisplay(
            backStack = backStack,
            onBack = { backStack.removeLastOrNull() },
            entryProvider = { key ->
                NavEntry(key) {
                    if (key == GalleryKey) {
                        ExampleGallery(examples, galleryState, onSelect = { backStack.add(it.title) })
                    } else {
                        ExampleScreen(
                            examples.first { it.title == key },
                            onBack = { backStack.removeLastOrNull() }
                        )
                    }
                }
            }
        )
    }
}

private data object GalleryKey

@Composable
private fun ExampleGallery(
    examples: List<Example>,
    listState: LazyGridState,
    onSelect: (Example) -> Unit
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        // As many columns as fit at a card's comfortable width: one on a phone, more as the
        // window widens, instead of one card stretched across a desktop or browser window.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = CARD_MIN_WIDTH),
            state = listState,
            modifier = Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { GalleryHero() }
            itemsIndexed(examples, key = { _, e -> e.title }) { index, example ->
                ExampleCard(example, index, onClick = { onSelect(example) })
            }
            item(span = { GridItemSpan(maxLineSpan) }) { GalleryFooter() }
        }
    }
}

private val CARD_MIN_WIDTH = 440.dp

private val PLATFORMS = listOf("Android", "iOS", "Desktop", "Web")

@Composable
private fun GalleryHero() {
    MapBanner(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)),
        seed = 3
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "MAPVIEW",
                style = MaterialTheme.typography.labelLarge,
                letterSpacing = 3.sp,
                color = Amber
            )
            Text(
                "Maps for\nKotlin Multiplatform",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                "One Compose map engine. Raster or vector tiles, routes, pins and GeoJSON " +
                    "\u2014 the same code on every screen.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.82f),
                modifier = Modifier.widthIn(max = 520.dp)
            )
            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PLATFORMS.forEach { PlatformPill(it) }
            }
        }
    }
}

@Composable
private fun PlatformPill(name: String) {
    Text(
        name,
        style = MaterialTheme.typography.labelMedium,
        color = Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun GalleryFooter() {
    Text(
        "Open source \u00b7 Apache-2.0 \u00b7 github.com/coderwise/mapview.mobile",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    )
}

private val BANNER_COLORS = listOf(
    Color(0xFF6750A4) to Color(0xFF2E1A5E),
    Color(0xFF00796B) to Color(0xFF0B3D3A),
    Color(0xFF3F51B5) to Color(0xFF1A2368)
)

@Composable
private fun ExampleCard(example: Example, index: Int, onClick: () -> Unit) {
    val (from, to) = BANNER_COLORS[index % BANNER_COLORS.size]
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        MapBanner(Modifier.fillMaxWidth().height(120.dp), from, to, seed = index + 1) {
            Text(
                example.module,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.28f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(example.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = example.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Cards in one grid row are sized by their own content, so a row only reads as
                // even if every summary takes the same four lines.
                minLines = 4,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "Open example \u2192",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun ExampleScreen(example: Example, onBack: () -> Unit) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        if (example.fillsScreen) {
            // The map takes the whole screen; the title and back button float over it.
            Box(Modifier.fillMaxSize().padding(inner)) {
                example.content()
                FloatingHeader(example, onBack, Modifier.align(Alignment.TopStart).padding(12.dp))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                FloatingHeader(example, onBack, Modifier.shadow(0.dp))
                Text(
                    text = example.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                example.content()
            }
        }
    }
}

/** Back button and title in one rounded plate, small enough to leave the map visible. */
@Composable
private fun FloatingHeader(example: Example, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .floating(28.dp)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
            .padding(end = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(BackArrow, contentDescription = "Back", tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.padding(vertical = 6.dp)) {
            Text(example.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                example.module,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/**
 * Material's `arrow_back`, drawn here rather than imported: the icon packs are a separate
 * artifact from Compose, and one glyph is not worth a dependency the copied code would
 * inherit. A text arrow was worse — a `TextButton` around "←" is a small, off-centre
 * character where a 48dp navigation control belongs.
 */
private val BackArrow: ImageVector = ImageVector.Builder(
    name = "ArrowBack",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
    autoMirror = true
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(20f, 11f)
        horizontalLineTo(7.83f)
        lineTo(13.42f, 5.41f)
        lineTo(12f, 4f)
        lineTo(4f, 12f)
        lineTo(12f, 20f)
        lineTo(13.41f, 18.59f)
        lineTo(7.83f, 13f)
        horizontalLineTo(20f)
        verticalLineTo(11f)
        close()
    }
}.build()

@Preview
@Composable
fun SampleAppPreview() {
    SampleApp()
}
