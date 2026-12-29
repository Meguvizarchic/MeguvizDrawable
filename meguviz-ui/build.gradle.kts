plugins {
    id("com.android.library")
    `maven-publish`
    signing
}

version = "1.2.3"
description = "MeguvizUI property adapter that gives a drawing recipe exclusive ownership of a View background."

android {
    namespace = "io.github.jichuo1.meguviz.drawable.ui"
    compileSdk = 37
    defaultConfig {
        // meguviz-ui-core declares API 27.
        minSdk = 27
        consumerProguardFiles("consumer-rules.pro")
        testApplicationId = "io.github.jichuo1.meguviz.drawable.uitest"
        testInstrumentationRunner = "io.github.jichuo1.meguviz.drawable.ui.test.UiInstrumentation"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    publishing { singleVariant("release") { withSourcesJar(); withJavadocJar() } }
}

kotlin {
    explicitApi()
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}

dependencies {
    // -Pmeguviz.againstPublished=true builds against the base library as released on Maven Central,
    // so a bridge cannot use API that exists only in this working tree (required for the Central bundle).
    if (providers.gradleProperty("meguviz.againstPublished").orNull == "true") {
        api(libs.drawable.android.released)
    } else {
        api(project(":android"))
    }
    api(libs.meguviz.ui.core)
    testImplementation(libs.junit)
}

// Bundle the license at the archive root, not as a runtime dependency.
tasks.withType<Zip>().matching { it.name == "bundleReleaseAar" || it.name == "sourceReleaseJar" }
    .configureEach {
        from(rootProject.file("LICENSE")) { into("META-INF") }
    }

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("candidate") {
                artifactId = "meguviz-drawable-meguviz-ui"
                from(components["release"])
                pom {
                    licenses {
                        license {
                            name.set("AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict)")
                            url.set("https://github.com/Meguvizarchic/MeguvizDrawable/blob/main/LICENSE")
                            distribution.set("repo")
                        }
                        license {
                            name.set("Apache 2.0-NC License")
                            url.set("https://github.com/Meguvizarchic/MeguvizDrawable/blob/main/LICENSE-APACHENC")
                            distribution.set("repo")
                        }
                    }
                }
            }
        }
        repositories {
            maven {
                name = "staging"
                url = rootProject.layout.buildDirectory.dir("staging-maven").get().asFile.toURI()
            }
        }
    }
}

apply(from = rootProject.file("gradle/central-publishing.gradle.kts"))
