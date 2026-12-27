import io.gitlab.arturbosch.detekt.Detekt
import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kover)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
}

val localProperties =
    Properties().apply {
        val localPropsFile = rootProject.file("local.properties")
        if (localPropsFile.exists()) {
            localPropsFile.inputStream().use { load(it) }
        }
    }

fun signingProp(key: String): String? = localProperties.getProperty(key) ?: System.getenv(key)

val stagedAssetsDir = layout.buildDirectory.dir("generated/callshieldAssets")

val stageBundledAssets =
    tasks.register<Sync>("stageBundledAssets") {
        from(rootProject.file("data")) {
            include(
                "spam_numbers.manifest.json",
                "spam_number_shards/**/*.json",
                "hot_numbers.json",
                "hot_ranges.json",
                "spam_domains.json",
                "community_watch.json",
                "spam_model_weights.json",
                "list_catalog.json",
            )
        }
        into(stagedAssetsDir)
    }

android {
    namespace = "com.sysadmindoc.callshield"
    compileSdk = 37
    // 37.2 adds CallResponse.Builder.setRejectedAsMissed. Calls to it stay behind an SDK_INT_FULL check.
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.sysadmindoc.callshield"
        minSdk = 29
        targetSdk = 36
        versionCode = 76
        versionName = "1.16.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    val releaseStoreFile = signingProp("RELEASE_STORE_FILE")
    val releaseStorePassword = signingProp("RELEASE_STORE_PASSWORD")
    val releaseKeyAlias = signingProp("RELEASE_KEY_ALIAS")
    val releaseKeyPassword = signingProp("RELEASE_KEY_PASSWORD")

    if (listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it != null }) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // -Pcallshield.qaInstall=true builds a copy that installs beside the real app.
    // On the release type it is the minified build signed with the debug key, so
    // R8 output can be checked on a phone without the release keystore.
    val qaInstall = providers.gradleProperty("callshield.qaInstall").orNull == "true"

    buildTypes {
        debug {
            isPseudoLocalesEnabled = true
            if (qaInstall) {
                applicationIdSuffix = ".qa"
                versionNameSuffix = "-qa"
                resValue("string", "qa_app_name", "CallShield QA")
                manifestPlaceholders["appLabel"] = "@string/qa_app_name"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo {
                include = false
            }
            if (qaInstall) {
                applicationIdSuffix = ".qa"
                versionNameSuffix = "-qa"
                resValue("string", "qa_app_name", "CallShield QA")
                manifestPlaceholders["appLabel"] = "@string/qa_app_name"
            }
            signingConfig =
                if (qaInstall) {
                    signingConfigs.getByName("debug")
                } else if (listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it != null }) {
                    signingConfigs.getByName("release")
                } else {
                    null
                }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // The QA install's app label is a resValue, and AGP 9 turns these off by default.
        resValues = true
    }

    sourceSets {
        getByName("main") {
            // The repository data directory also contains raw community
            // submissions and maintainer notes. Stage an explicit runtime
            // allowlist instead of recursively packaging that directory. AGP 9
            // refuses a Provider here, and preBuild already orders the staging task.
            assets.directories += stagedAssetsDir.get().asFile.path
        }
        // Test fixtures both suites use, such as the hand-built pre-export
        // databases the JVM and instrumented migration tests both upgrade.
        getByName("test").kotlin.directories += "src/sharedTest/java"
        getByName("androidTest").kotlin.directories += "src/sharedTest/java"
    }

    lint {
        // Partial community translations are supported by design
        // (docs/TRANSLATING.md): Android falls back to English per string,
        // and scripts/check_translations.py gates specifier drift, plural
        // coverage, and locale registration. Left enabled, MissingTranslation
        // hard-fails the build for every string a contributor has not
        // translated yet, which would block any partial translation landing.
        disable += "MissingTranslation"
        // A string nothing references still goes to translators and counts in
        // the zh-rCN coverage figure; the August redesign left 101 behind.
        error += "UnusedResources"
    }

    testOptions {
        unitTests {
            // Robolectric needs merged Android resources/manifest to run the
            // real framework classes off-device. returnDefaultValues stays
            // OFF intentionally — it masks real bugs; Robolectric shadows
            // provide genuine framework behavior instead.
            isIncludeAndroidResources = true

            all {
                // Gradle's 512 MB default ran out of heap in full runs: one worker
                // loads android-all for SDK 29, 30, 32, 33, 34, 35 and 36, and
                // CopyConfirmationTest's 32/33 jars came last and failed to load.
                it.maxHeapSize = "2g"
                // Robolectric 4.17 reaches into JDK internals (SharedSecrets for raw
                // FileDescriptors once an SDK 36 application starts), and Java 17+
                // refuses that without these opens. The list is the one Robolectric's
                // getting-started guide gives for JDK 17 and later.
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                    "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
                )
                // The wall-clock ceilings in HotPathBenchmarkTest and RaceTest
                // were read from this property but nothing ever set it, so a
                // loaded machine (parallel builds are routine here) could flake
                // them. Raise it with -PbenchHeadroom=3 on a slow or busy host.
                it.systemProperty(
                    "callshield.benchHeadroom",
                    (project.findProperty("benchHeadroom") as String?) ?: "1.0",
                )
                // HttpClient.shared resolves only loopback hosts under this, so
                // no unit test can post to the live report Worker again.
                it.systemProperty("callshield.unitTest", "true")
                // ExportedSchemaMigrationTest migrates a database built from every
                // exported Room schema; a schema change has to rerun it.
                val roomSchemas = file("schemas/com.sysadmindoc.callshield.data.local.AppDatabase")
                it.systemProperty("callshield.roomSchemas", roomSchemas.absolutePath)
                it.inputs
                    .dir(roomSchemas)
                    .withPropertyName("roomSchemas")
                    .withPathSensitivity(PathSensitivity.RELATIVE)
            }
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

hilt {
    enableAggregatingTask = true
}

kover {
    reports {
        variant("debug") {
            filters {
                includes {
                    classes(
                        "com.sysadmindoc.callshield.data.*",
                        "com.sysadmindoc.callshield.util.*",
                        "com.sysadmindoc.callshield.permissions.*",
                        "com.sysadmindoc.callshield.service.*",
                    )
                }
                excludes {
                    // Exclude Room-generated artifacts and DAOs (no JVM-test
                    // coverage by design), but NOT the whole package: it also
                    // holds AppDatabase's corruption detection and recovery,
                    // which sits on the screening path and does have JVM tests
                    // (AppDatabaseCorruptionTest). Excluding it wholesale let
                    // that logic lose its tests without the gate noticing.
                    classes(
                        "com.sysadmindoc.callshield.data.local.*_Impl",
                        "com.sysadmindoc.callshield.data.local.*Dao*",
                    )
                }
            }
            verify {
                rule("debug line coverage") {
                    minBound(75)
                }
            }
        }
    }
}

ktlint {
    version.set(libs.versions.ktlintCli.get())
    android.set(true)
    outputToConsole.set(true)
    ignoreFailures.set(false)
    reporters {
        reporter(ReporterType.PLAIN)
        reporter(ReporterType.CHECKSTYLE)
    }
}

detekt {
    toolVersion = libs.versions.detekt.get()
    buildUponDefaultConfig = true
    config.setFrom(file("config/detekt/detekt.yml"))
    parallel = true
    ignoreFailures = false
    source.setFrom(
        "src/main/java",
        "src/test/java",
        "src/androidTest/java",
        "src/sharedTest/java",
    )
    basePath = rootDir.absolutePath
}

tasks.withType<Detekt>().configureEach {
    jvmTarget = "17"
    reports {
        html.required.set(true)
        xml.required.set(true)
        sarif.required.set(true)
        md.required.set(false)
    }
}

// CI runs this task by name. Running ktlintCheck alone says nothing about detekt
// or lint, so their findings used to surface only after the push.
tasks.register("staticChecks") {
    group = "verification"
    description = "Runs the static checks CI runs: ktlint, detekt and Android lint."
    dependsOn("ktlintCheck", "detekt", "lintDebug")
}

tasks.named("check") {
    dependsOn(rootProject.tasks.named("verifyDebugApkPrivacy"))
    dependsOn(rootProject.tasks.named("verifyBackupPrivacyRules"))
    dependsOn(rootProject.tasks.named("verifyPipelineTests"))
    dependsOn(rootProject.tasks.named("verifyTrackedSigningSecrets"))
    dependsOn(rootProject.tasks.named("verifyReleaseSigningPolicyTests"))
}

tasks.named("preBuild") {
    dependsOn(stageBundledAssets)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.paging.compose)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    // work-runtime-ktx has been an empty jar since 2.9.0; its coroutine APIs live in work-runtime.
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.okhttp)
    // Used directly (okio.Buffer), so pinned here rather than left to OkHttp's transitive version.
    implementation(libs.okio)
    implementation(libs.moshi)
    ksp(libs.moshi.kotlin.codegen)
    // The AndroidX libraries only ask for coroutines 1.9.0. 1.11.0 stops R8 from
    // collecting the coroutines behind shareIn and stateIn in release builds.
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    constraints {
        // No app code calls it: Lifecycle, Navigation and SavedState bring it in at
        // 1.7.3. The release has to carry the version the tests run.
        implementation(libs.kotlinx.serialization.core)
        // The same gap: WorkManager and ProfileInstaller bring 1.1.0 to the
        // release, the test libraries 1.2.0 to the unit tests.
        implementation(libs.androidx.concurrent.futures)
        implementation(libs.androidx.concurrent.futures.ktx)
    }
    debugImplementation(libs.androidx.ui.tooling)
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.serialization.json)
    // Declared, not borrowed from the Compose test library: tests reproduce
    // exceptions escaping the app scope with its exception collector.
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
    // Robolectric renders whole screens for checks that belong in every unit run.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    // Instrumentation tests (emulator / device)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
