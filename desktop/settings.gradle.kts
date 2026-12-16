// The Bright Ideas desktop app: a separate build from Light's SDK (one folder up), so the two
// never interfere. It compiles the phone tool's canvas model straight from ../tool.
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

rootProject.name = "bright-ideas-desktop"
