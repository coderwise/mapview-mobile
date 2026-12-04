# Coderwise Map View

[![CI](https://github.com/coderwise/mapview-mobile/actions/workflows/ci.yml/badge.svg)](https://github.com/coderwise/mapview-mobile/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/com.coderwise.libs/map-view)](https://central.sonatype.com/artifact/com.coderwise.libs/map-view)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

A tile map for Kotlin Multiplatform, built from small parts so you take the pieces you need.
Android, iOS (device and simulator), Desktop, JS and Wasm/JS, with a Compose Multiplatform API.
Native desktop too: `map-view-core` builds for `macosArm64`, `linuxX64`, `linuxArm64` and `mingwX64`;
the Compose modules for `macosArm64` only (experimental in Compose; consumers set
`org.jetbrains.compose.experimental.macos.enabled=true`), until Compose publishes Linux and Windows.
Open source under Apache 2.0 and published to **Maven Central** under `com.coderwise.libs`: add
`mavenCentral()` and a dependency, no credentials needed.

> Versions are `0.x`, so APIs can still change between releases. These modules used to live in
> [libs-mobile](https://github.com/coderwise/libs-mobile); coordinates, module names and tags are
> unchanged.

```kotlin
// build.gradle.kts, in commonMain
implementation("com.coderwise.libs:map-view:0.5.0")
```

## Quick start

A raster map: `MapView` places tiles, `TileQueue` fetches them, `RasterSlot` draws them, and you
decide how a tile is fetched. Add the three modules, plus any HTTP client:

```kotlin
// build.gradle.kts
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("com.coderwise.libs:map-view:0.5.0")              // MapView, camera, gestures
            implementation("com.coderwise.libs:map-view-tiles:0.5.0")        // TileQueue
            implementation("com.coderwise.libs:map-view-tiles-raster:0.5.0") // RasterSlot
            implementation("io.ktor:ktor-client-core:3.6.2")                 // or any HTTP client
        }
    }
}
```

```kotlin
@Composable
fun Map() {
    val camera = rememberMapCameraState(center = LatLon(52.52, 13.405), zoom = 11f)
    val tiles = remember { MapState<ImageBitmap>(zoomRange = 0..19) }
    val scope = rememberCoroutineScope()
    val http = remember { HttpClient() }
    DisposableEffect(http) { onDispose { http.close() } }

    // Fills `tiles` with whatever the view currently needs, nearest the middle first.
    remember { TileQueue(scope, tiles, capacity = 96) { key -> http.tile(key) } }

    Box(Modifier.fillMaxSize().mapGestures(camera)) {
        MapView(camera, Modifier.fillMaxSize()) {
            layer(tiles) { key -> tiles.shown(key)?.let { RasterSlot(it.content, it.src) } }
        }
    }
}
```

Fetching is yours: `TileQueue` takes a `suspend (TileKey) -> ImageBitmap?` and does not care how
it is produced. This one reads OpenStreetMap over Ktor:

```kotlin
suspend fun HttpClient.tile(key: TileKey): ImageBitmap? = runCatching {
    val response = get("https://tile.openstreetmap.org/${key.z}/${key.x}/${key.y}.png") {
        header(HttpHeaders.UserAgent, "MyApp/1.0 (me@example.com)") // your own, per OSM's policy
    }
    if (!response.status.isSuccess()) return@runCatching null
    val bytes = response.readRawBytes()
    withContext(Dispatchers.Default) { bytes.decodeToImageBitmap() }
}.getOrNull()
```

Ktor also needs an engine per platform (`ktor-client-okhttp` on Android, `-darwin` on iOS, `-java`
on desktop, `-js` on the web). OpenStreetMap's
[tile policy](https://operations.osmfoundation.org/policies/tiles/) asks for the credit on
screen. A complete, runnable version with overlays is in the
[sample](sample/common/src/commonMain/kotlin/com/coderwise/libs/sample/ui/MapViewExample.kt).

| Library | Version | What it gives you |
|---|---|---|
| [`map-view`](map-view) | `0.5.0` | The map itself: layered tiles, camera and gestures, and overlays placed by coordinate. See its [README](map-view/README.md). |
| `map-view-tiles` | `0.5.0` | Tile loading that fills the screen from the centre outward, and keeps something on screen while a tile arrives. |
| `map-view-tiles-raster` | `0.5.0` | Image tiles. |
| `map-view-tiles-vector` | `0.5.0` | Vector (MVT) tiles with a restyleable look, widths that scale with zoom, labels, and "what did I just tap on". |
| [`map-view-geojson`](map-view-geojson) | `0.5.0` | GeoJSON on the map: points, lines and polygons, styled per layer, tappable. |
| [`map-view-core`](map-view-core) | `0.5.0` | The tile address type, with no UI dependency — for tile caches and other code that handles tiles without drawing them. |

A live gallery of the map on all five platforms is in [`sample/`](sample); see its
[README](sample/README.md).

## Contributing

Building and releasing are in [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Apache License 2.0 — see [LICENSE](LICENSE).
