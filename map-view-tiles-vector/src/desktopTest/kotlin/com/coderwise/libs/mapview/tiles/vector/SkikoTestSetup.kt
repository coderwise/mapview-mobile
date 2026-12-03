package com.coderwise.libs.mapview.tiles.vector

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation

/**
 * Compose 1.13 no longer installs its Skia graphics backend by itself: without this, `Path()` and
 * text measuring throw "No Compose UI graphics implementation is registered" outside a window.
 * Registering is idempotent, so every test class can call it from its initialiser.
 */
@OptIn(InternalComposeUiApi::class)
internal fun useSkiko() = registerSkikoComposeImplementation()
