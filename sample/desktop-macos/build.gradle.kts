plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

// The same gallery as :sample:desktop-jvm, built as a native macOS executable instead of a JVM app:
// no JDK to run it. Compose's macOS support is experimental, see gradle.properties.
kotlin {
    macosArm64 {
        binaries.executable {
            entryPoint = "com.coderwise.libs.sample.desktopmacos.main"
        }
    }

    sourceSets {
        macosMain.dependencies {
            implementation(project(":sample:common"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
        }
    }
}
