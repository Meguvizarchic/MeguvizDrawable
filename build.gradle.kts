plugins {
    base
    // On the build classpath only, so AGP's built-in Kotlin uses this compiler for the bridge modules.
    // The Java-only modules compile no Kotlin and are unaffected.
    // AGP must be loaded in the same class loader as the Kotlin plugin it integrates with.
    id("com.android.library") apply false
    id("org.jetbrains.kotlin.android") apply false
    id("org.jetbrains.kotlin.plugin.compose") apply false
}

allprojects {
    group = "io.github.jichuo1.meguviz"
}

tasks.named("check") {
    // Every module the selected profile includes: core always, plus the Android and bridge modules.
    dependsOn(provider { subprojects.map { "${it.path}:check" } })
}

// Central Portal upload bundle.
// The zip is a Maven repository layout of all 6 working-tree modules with signatures and checksums,
// decoupled from the -Pmeguviz.againstPublished=true CI backward-compatibility check:
//   - Full 6-module Central release bundle:
//       gradlew -Pmeguviz.profile=bridges -Pmeguviz.sign=true centralBundle
//   - CI backward-compatibility check of Central-bound bridges against released 1.0.0 base:
//       gradlew -Pmeguviz.profile=bridges -Pmeguviz.againstPublished=true :compose:check :meguviz-android:check :meguviz-ui:check
val centralModules = listOf(":core", ":android", ":compose", ":meguviz-android", ":meguviz-ui", ":lumen")

val cleanCentralMaven = tasks.register<Delete>("cleanCentralMaven") {
    delete(layout.buildDirectory.dir("central-maven"))
}

tasks.register<Zip>("centralBundle") {
    group = "publishing"
    description = "Builds the Maven Central upload bundle for all 6 MeguvizDrawable modules."
    val signEnabled = providers.gradleProperty("meguviz.sign").map { it == "true" }.orElse(false)
    val againstPublished = providers.gradleProperty("meguviz.againstPublished").map { it == "true" }.orElse(false)
    val missingModules = centralModules.filter { findProject(it) == null }
    val includedVersions = centralModules.mapNotNull { path ->
        findProject(path)?.let { module -> path to module.version.toString() }
    }
    dependsOn(cleanCentralMaven)
    centralModules.filter { findProject(it) != null }.forEach {
        dependsOn("$it:publishCandidatePublicationToCentralBundleRepository")
    }
    subprojects.forEach { module ->
        module.tasks.matching { it.name == "publishCandidatePublicationToCentralBundleRepository" }
            .configureEach { mustRunAfter(cleanCentralMaven) }
    }
    doFirst {
        check(missingModules.isEmpty()) {
            "centralBundle requires -Pmeguviz.profile=bridges so all 6 modules are included (missing: ${missingModules.joinToString()})"
        }
        check(signEnabled.get()) {
            "centralBundle requires -Pmeguviz.sign=true"
        }
        check(!againstPublished.get()) {
            "centralBundle packages all 6 working-tree modules together and must not be run with -Pmeguviz.againstPublished=true " +
                "(use -Pmeguviz.againstPublished=true only for CI backward-compatibility checks against the released 1.0.0 base library)"
        }
        val distinctVersions = includedVersions.map { it.second }.distinct()
        check(distinctVersions.size == 1) {
            "centralBundle requires consistent versions across all 6 modules, found: $includedVersions"
        }
    }
    from(layout.buildDirectory.dir("central-maven")) { exclude("**/maven-metadata.xml*") }
    destinationDirectory.set(layout.buildDirectory.dir("central"))
    archiveFileName.set("meguviz-drawable-${project(":core").version}-central-bundle.zip")
}
