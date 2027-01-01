import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
java { targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(project(":ui"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    testImplementation(kotlin("test-junit"))
}

val number = providers.gradleProperty("placebo.version").get()

compose.desktop.application {
    mainClass = "io.github.onlyports.placebo.MainKt"
    jvmArgs("-Dplacebo.version=$number", "-Xmx256m")
    nativeDistributions {
        targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
        packageName = "Placebo"
        packageVersion = number.replaceFirst(Regex("^0"), "1") // installers of macOS want a number that does not begin with zero
        description = "Placebo, VLESS and AmneziaWG for the whole computer"
        licenseFile = rootProject.file("LICENSE")
        appResourcesRootDir = layout.buildDirectory.dir("service") // made by build-service.sh
        modules("jdk.unsupported")
        macOS {
            bundleID = "io.github.onlyports.placebo"
            iconFile = file("icons/placebo.icns")
        }
        windows {
            iconFile = file("icons/placebo.ico")
            menu = true
            perUserInstall = true
            upgradeUuid = "6f0e2a52-5d0c-4b0e-9a53-0f5a7f0b8b61"
        }
        linux { iconFile = file("icons/placebo.png") }
    }
    buildTypes.release.proguard.isEnabled = false
}

sourceSets.main { resources.srcDir(layout.buildDirectory.dir("licenses")) } // made by licenses.sh

// The program next to the window: the core, which holds the connection.
val service = rootProject.file("desktop/build/service/${system()}/placebo-service${if (isWindows()) ".exe" else ""}").path
tasks.withType<JavaExec>().configureEach { systemProperty("placebo.service", service) }
tasks.test { systemProperty("placebo.service", service) }

fun isWindows() = System.getProperty("os.name").startsWith("Windows")

/** As the plugin calls the folders for one system. */
fun system(): String {
    val name = System.getProperty("os.name")
    val os = if (isWindows()) "windows" else if (name.startsWith("Mac")) "macos" else "linux"
    return os + if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) "-arm64" else "-x64"
}
