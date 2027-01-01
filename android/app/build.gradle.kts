plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.onlyports.placebo"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.onlyports.placebo"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = providers.gradleProperty("placebo.version").get()
    }
    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
        localeFilters += listOf("en", "ru") // the libraries bring eighty more, a mix would be worse than English
    }
    sourceSets["main"].res.directories += "../../ui/src/commonMain/composeResources" // the texts and pictures for what the system draws
    buildFeatures {
        compose = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    splits {
        abi { // one APK for one kind of processor, the core takes most of it
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }
    packaging {
        jniLibs.useLegacyPackaging = true // packed, because people pass the file on by hand: 13 MB instead of 35
    }
    lint {
        disable += "UnusedResources" // the texts and pictures of the pages lie there for all systems
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    dependenciesInfo { // an encrypted list for one store, others can not read what it says
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(project(":ui"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.zxing:core:3.6.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.84.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.84.0")
    testImplementation(platform("androidx.compose:compose-bom:2026.08.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation(platform("androidx.compose:compose-bom:2026.08.00"))
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
