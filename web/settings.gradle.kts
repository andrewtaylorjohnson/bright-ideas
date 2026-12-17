// The Bright Ideas website: the canvas editor built for web browsers (Kotlin/Wasm + Compose
// Multiplatform). A separate build from Light's SDK (one folder up), like ../desktop. It compiles
// the phone tool's shared code straight from ../tool, and the sync server (../server) serves it.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "bright-ideas-web"
