plugins {
    id("com.android.library")
    `maven-publish`
    signing
}

version = "1.2.3"
description = "Android Drawable implementation and View binding adapters built on meguviz-drawable-core."

android {
    namespace = "io.github.jichuo1.meguviz.drawable.android"
    compileSdk = 37
    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
        testApplicationId = "io.github.jichuo1.meguviz.drawable.contracttest"
        testInstrumentationRunner = "io.github.jichuo1.meguviz.drawable.android.test.ContractInstrumentation"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    publishing { singleVariant("release") { withSourcesJar(); withJavadocJar() } }
}

dependencies {
    api(project(":core"))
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
                artifactId = "meguviz-drawable-android"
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
