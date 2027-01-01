import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "io.github.onlyports.placebo.ui"
        compileSdk = 37
        minSdk = 26
        androidResources.enable = true
    }
    jvm("desktop") { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    sourceSets {
        commonMain.dependencies {
            api(project(":shared"))
            api("org.jetbrains.compose.foundation:foundation:1.12.2")
            api("org.jetbrains.compose.components:components-resources:1.12.2")
            api("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
        }
    }
}

compose.resources {
    publicResClass = true // the apps draw some pages of their own
    packageOfResClass = "io.github.onlyports.placebo.ui.res"
}
