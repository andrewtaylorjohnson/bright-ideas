import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    kotlin("multiplatform") version "2.4.21"
    kotlin("plugin.compose") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("org.jetbrains.compose") version "1.13.0"
}

// The phone tool's shared code (canvas model, editor, drawing, sync client), copied from ../tool
// on every build like the desktop's. Its few JVM-only bits (java.io.File, UUID, System, Math,
// synchronized) are pointed at small browser stand-ins (platform/Jvm.kt, the Shims.kt files), so
// the phone's code stays exactly as it is.
val sharedSrc = layout.buildDirectory.dir("shared-src")
val copyShared by tasks.registering(Sync::class) {
    from("../tool/src/main/kotlin") {
        include(
            "com/andre/ideas/model/**", "com/andre/ideas/ToolIcons.kt", "com/andre/ideas/ListText.kt",
            "com/andre/ideas/AudioDraw.kt", "com/andre/ideas/CanvasController.kt", "com/andre/ideas/SyncClient.kt",
        )
    }
    into(sharedSrc)
    filteringCharset = "UTF-8"
    filter { line ->
        line.replace("import java.io.File", "import com.andre.ideas.web.platform.File")
            .replace("import java.io.BufferedOutputStream", "import com.andre.ideas.web.platform.BufferedOutputStream")
            .replace("import java.util.UUID", "import com.andre.ideas.web.platform.UUID")
    }
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName = "bright-ideas"
        browser {
            commonWebpackConfig { outputFileName = "bright-ideas.js" }
        }
        binaries.executable()
    }

    sourceSets {
        wasmJsMain {
            kotlin.srcDir(copyShared)
        }
        wasmJsMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("io.ktor:ktor-client-core:3.4.2")
            implementation("io.ktor:ktor-client-js:3.4.2")
            implementation("org.jetbrains.kotlinx:kotlinx-browser:0.5.0")
            implementation("io.github.g0dkar:qrcode-kotlin:4.5.0")
            implementation("org.jetbrains.compose.runtime:runtime:1.13.0")
            implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
            implementation("org.jetbrains.compose.ui:ui:1.13.0")
            implementation("org.jetbrains.compose.material3:material3:1.9.0")
        }
    }
}

// Binaryen (the WebAssembly optimiser) has no build for Windows on ARM, and the Kotlin plugin
// asks for one that doesn't exist. Use the x86-64 Windows build (Windows runs it on ARM),
// unpacked once into ~/.gradle/binaryen, or one named by -PbinaryenDir / BINARYEN_DIR. It must
// be the version this Kotlin expects (2.4.21: 130); an older one breaks the optimised build.
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin> {
    val dir = (findProperty("binaryenDir") as String?) ?: System.getenv("BINARYEN_DIR")
        ?: "${System.getProperty("user.home")}/.gradle/binaryen/binaryen-version_130"
    val exe = file("$dir/bin/wasm-opt" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "")
    if (exe.isFile) {
        the<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec>().apply {
            download.set(false)
            command.set(exe.path)
        }
    }
}
