pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
    plugins {
        id("com.android.library") version "9.5.3"
        // Declared for the optional bridge modules only; the Java modules compile no Kotlin.
        id("org.jetbrains.kotlin.android") version "2.5.0"
        id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "MeguvizDrawable"
// host: pure Java core. android: plus the Android module. bridges: plus the optional bridge artifacts.
val profile = providers.gradleProperty("meguviz.profile").orElse("host").get()
require(profile in setOf("host", "android", "bridges")) { "meguviz.profile must be host, android or bridges" }
include(":core")
if (profile != "host") include(":android")
if (profile == "bridges") include(":compose", ":meguviz-android", ":meguviz-ui", ":lumen")
