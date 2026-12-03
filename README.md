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
implementation("com.coderwise.libs:map-view:0.4.0")
```

| Library | Version | What it gives you |
|---|---|---|
| [`map-view`](map-view) | `0.4.0` | The map itself: layered tiles, camera and gestures, and overlays placed by coordinate. See its [README](map-view/README.md). |
| `map-view-tiles` | `0.4.0` | Tile loading that fills the screen from the centre outward, and keeps something on screen while a tile arrives. |
| `map-view-tiles-raster` | `0.4.0` | Image tiles. |
| `map-view-tiles-vector` | `0.4.0` | Vector (MVT) tiles with a restyleable look, widths that scale with zoom, labels, and "what did I just tap on". |
| [`map-view-geojson`](map-view-geojson) | `0.4.0` | GeoJSON on the map: points, lines and polygons, styled per layer, tappable. |
| [`map-view-core`](map-view-core) | `0.4.0` | The tile address type, with no UI dependency — for tile caches and other code that handles tiles without drawing them. |

A live gallery of the map on all five platforms is in [`sample/`](sample); see its
[README](sample/README.md).

## Contributing

Building and releasing are in [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Apache License 2.0 — see [LICENSE](LICENSE).
