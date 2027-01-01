plugins {
    val kotlin = "2.5.0"
    val android = "9.5.3"
    id("com.android.application") version android apply false
    id("com.android.kotlin.multiplatform.library") version android apply false
    id("org.jetbrains.kotlin.multiplatform") version kotlin apply false
    id("org.jetbrains.kotlin.jvm") version kotlin apply false
    id("org.jetbrains.kotlin.plugin.compose") version kotlin apply false
    id("org.jetbrains.kotlin.plugin.serialization") version kotlin apply false
    id("org.jetbrains.compose") version "1.12.2" apply false
}
