@file:OptIn(ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    android {
        namespace = "com.coderwise.libs.sample.common"
        compileSdk {
            version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = 1 }
        }
        minSdk = libs.versions.minSdk.get().toInt()
        withHostTest {}
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "SampleCommon"
            isStatic = true
        }
    }
    macosArm64()
    js { browser(); binaries.executable() }
    wasmJs { browser(); binaries.executable() }
    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            implementation(project(":map-view"))
            implementation(project(":map-view-geojson"))
            implementation(project(":map-view-tiles"))
            implementation(project(":map-view-tiles-raster"))
            implementation(project(":map-view-tiles-vector"))
            // The tile cache and the controls are the sample's own code (sample/cache and
            // sample/controls): copy them if you want them. okio is what FileTileStore is made from.
            implementation(libs.okio)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.preview)
            // The gallery is a NavDisplay.
            implementation(libs.navigation3.ui)
            // The engine fetches nothing itself, so pointing it at a real tile server is the
            // sample's job.
            implementation(libs.ktor.client.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.okio.fakefilesystem)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.compose.tooling)
        }
        // iOS and macOS share the Darwin engine.
        appleMain.dependencies { implementation(libs.ktor.client.darwin) }
        jsMain.dependencies { implementation(libs.ktor.client.js) }
        wasmJsMain.dependencies { implementation(libs.ktor.client.js) }
        getByName("desktopMain").dependencies { implementation(libs.ktor.client.okhttp) }
    }
}
