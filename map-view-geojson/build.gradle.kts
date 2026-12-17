import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.maven.publish.vanniktech)
}

group = "com.coderwise.libs"
version = providers.gradleProperty("libVersion").getOrElse("0.0.0-LOCAL")

@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
kotlin {
    android {
        namespace = "com.coderwise.libs.mapview.geojson"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        withHostTest {}
    }
    iosArm64(); iosSimulatorArm64()
    // Compose publishes no Linux or Windows target yet.
    macosArm64()
    js {
        browser()
        binaries.executable()
    }
    wasmJs {
        browser()
        binaries.executable()
    }
    jvm("desktop") {
        // Bytecode for Java 17, whatever JDK builds this: a desktop app on 17 or 21 must be able to load it.
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        commonMain.dependencies {
            // api: LatLon and MapOverlayScope are in every signature here.
            api(project(":map-view"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        // A shape is drawn into a Path and tapped through real pointers, and neither is real
        // without a host behind it. One host is enough: the code under test is common.
        getByName("desktopTest") {
            dependencies {
                implementation(libs.compose.ui.test)
                implementation(libs.compose.ui.test.junit4)
                implementation(compose.desktop.currentOs)
            }
        }
    }
}

// See CONTRIBUTING.md for publishing notes. Version from the release tag (-PlibVersion, set by the publish
// workflow); local builds default to 0.0.0-LOCAL.
mavenPublishing {
    publishToMavenCentral()

    if (project.hasProperty("sign")) {
        signAllPublications()
    }

    coordinates(
        "com.coderwise.libs",
        "map-view-geojson",
        providers.gradleProperty("libVersion").getOrElse("0.0.0-LOCAL"),
    )

    pom {
        name.set("Coderwise Map View GeoJSON")
        description.set("GeoJSON for com.coderwise.libs:map-view, drawn as an overlay: points, lines and polygons with holes, multi-geometries, styled per layer, gated by zoom, and tappable. A small model of its own and a parser for a JSON string, and the drawing as a DrawScope function for a map that is not on screen. Depends on nothing but Compose.")
        inceptionYear.set("2026")
        url.set("https://github.com/coderwise/mapview-mobile")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("coderwise")
                name.set("Coderwise")
                url.set("https://github.com/coderwise")
            }
        }
        scm {
            url.set("https://github.com/coderwise/mapview-mobile")
            connection.set("scm:git:git://github.com/coderwise/mapview-mobile.git")
            developerConnection.set("scm:git:ssh://git@github.com/coderwise/mapview-mobile.git")
        }
    }
}
