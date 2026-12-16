import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.3.20"
    kotlin("plugin.compose") version "2.3.20"
    kotlin("plugin.serialization") version "2.3.20"
    id("org.jetbrains.compose") version "1.13.0"
}

group = "com.andre.ideas"
version = "1.0.0"

// The phone tool's canvas model (elements, every edit, undo, smoothing, JSON) and its tool icons
// are shared, not copied by hand: this copies them from ../tool on every build, so the desktop
// always reads and writes canvases exactly the way the phone does.
val sharedSrc = layout.buildDirectory.dir("shared-src")
val copyShared by tasks.registering(Sync::class) {
    from("../tool/src/main/kotlin") {
        include("com/andre/ideas/model/**", "com/andre/ideas/ToolIcons.kt", "com/andre/ideas/ListText.kt", "com/andre/ideas/AudioDraw.kt")
    }
    into(sharedSrc)
}

sourceSets.main {
    kotlin.srcDir(copyShared)
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(17)
}

// A check against the real phone (see LiveCheck.kt). Runs from the LightPhone folder, where
// Light Studio keeps the phone's address and key.
tasks.register<JavaExec>("liveCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.andre.ideas.desktop.LiveCheckKt"
    workingDir = rootDir.parentFile.parentFile
}

// Draws the screens to PNGs without a window (see RenderCheck.kt).
tasks.register<JavaExec>("renderCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.andre.ideas.desktop.RenderCheckKt"
    workingDir = rootDir.parentFile.parentFile
    args(layout.buildDirectory.dir("render").get().asFile.path)
}

compose.desktop {
    application {
        mainClass = "com.andre.ideas.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Bright Ideas"
            packageVersion = "1.0.0"
            description = "Bright Ideas canvases on the desktop, synced with a Light Phone over USB"
            modules("java.net.http", "java.desktop")
        }
    }
}

tasks.register<JavaExec>("fontCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.andre.ideas.desktop.FontCheckKt"
}

// Records two seconds from the computer's microphone and checks the clip (see MicCheck.kt).
tasks.register<JavaExec>("micCheck") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.andre.ideas.desktop.MicCheckKt"
}
