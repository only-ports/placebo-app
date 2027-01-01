pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "placebo"

include(":shared") // what the app does, for every platform
include(":ui") // the screens in Compose, for Android and computers
include(":android")
include(":desktop")
project(":android").projectDir = file("android/app")
