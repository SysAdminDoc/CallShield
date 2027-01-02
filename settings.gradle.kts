pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// Build tooling (AGP, lint, KSP, the test runners) pulls these in transitively at
// versions with published advisories. None of them ships in the APK. A lower request
// is raised to the first fixed release and newer ones are left alone, on every project
// configuration and build-script classpath. The BouncyCastle modules move together,
// and so do the Logback ones.
val securityFloors =
    mapOf(
        "com.google.guava:guava" to "33.8.0", // GHSA-xxph-c9ww-hj94, GHSA-v5x9-67m3-7m56
        "org.bouncycastle:bcprov-jdk18on" to "1.87", // GHSA-9pwp-9qqc-pr26
        "org.bouncycastle:bcpkix-jdk18on" to "1.87",
        "org.bouncycastle:bcutil-jdk18on" to "1.87",
        "org.jsoup:jsoup" to "1.24.1", // GHSA-65r4-943x-97jj
        "com.google.protobuf:protobuf-javalite" to "3.25.5", // GHSA-735f-pc8j-v9w8
        "org.apache.commons:commons-lang3" to "3.18.0", // GHSA-j288-q9x7-2f5v
        "org.apache.httpcomponents:httpclient" to "4.5.13", // GHSA-7r82-7xv7-xcpj
        "ch.qos.logback:logback-core" to "1.5.34", // GHSA-jhq6-gfmj-v8fx, GHSA-p47f-322f-whfh, GHSA-qqpg-mvqg-649v
        "ch.qos.logback:logback-classic" to "1.5.34",
        "io.opentelemetry:opentelemetry-api" to "1.69.0", // GHSA-ccrj-gw8r-854m, GHSA-rcgg-9c38-7xpx, GHSA-rhhp-9w3f-775x
        "io.opentelemetry:opentelemetry-context" to "1.69.0",
        "org.bitbucket.b_c:jose4j" to "0.9.6", // GHSA-3677-xxcr-wjqv, via AGP's bundletool
        "org.freemarker:freemarker" to "2.3.35", // GHSA-27j2-h3m2-8237, via Kover's reporter
        "org.jdom:jdom2" to "2.0.6.1", // GHSA-2363-cqg2-863c, via jetifier-processor
    )

// The org.lz4 line ends at a relocation to at.yawk.lz4, so a floor on its own
// coordinates has nothing to raise to. ktlint 2.0.0 brings in org.lz4 1.7.1.
val securityMoves =
    mapOf(
        // GHSA-vqf4-7m7x-wgfc, GHSA-cmp6-m4wj-q63q, GHSA-xx22-p4ch-683r, GHSA-4v53-57pg-c464,
        // GHSA-6cx8-rjf8-pr8g, GHSA-343h-94h5-c4wr, GHSA-gm45-99xc-r7wv, GHSA-mcr4-qmvw-px4g,
        // GHSA-7hwq-8cqw-2vx2
        "org.lz4:lz4-java" to "at.yawk.lz4:lz4-java:1.17.1",
    )

fun numericVersion(version: String): List<Int>? = version.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }

fun isBelowFloor(
    version: String,
    floor: String,
): Boolean {
    val have = numericVersion(version) ?: return false
    val want = numericVersion(floor) ?: return false
    for (i in 0 until maxOf(have.size, want.size)) {
        val a = have.getOrElse(i) { 0 }
        val b = want.getOrElse(i) { 0 }
        if (a != b) return a < b
    }
    return false
}

gradle.allprojects {
    val raiseToFloor =
        Action<DependencyResolveDetails> {
            securityMoves["${requested.group}:${requested.name}"]?.let { target ->
                useTarget(target)
                because("security floor for a build-tool dependency that changed coordinates")
                return@Action
            }
            val floor = securityFloors["${requested.group}:${requested.name}"] ?: return@Action
            val version = requested.version ?: return@Action
            if (!isBelowFloor(version, floor)) return@Action
            // Guava publishes -jre and -android flavors of each release; keep the one asked for.
            val flavor = if (requested.name != "guava") "" else if (version.endsWith("-android")) "-android" else "-jre"
            useVersion(floor + flavor)
            because("security floor for a build-tool dependency")
        }
    buildscript.configurations.configureEach { resolutionStrategy.eachDependency(raiseToFloor) }
    configurations.configureEach { resolutionStrategy.eachDependency(raiseToFloor) }
}

rootProject.name = "CallShield"
include(":app")
