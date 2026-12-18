package com.sysadmindoc.callshield.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * Moshi adapters for GitHubDataSource's payload classes are generated at compile
 * time by KSP (`@JsonClass(generateAdapter = true)`), so R8 never needs
 * reflection metadata to construct them. This test guards against reintroducing
 * unannotated JSON payload classes or `KotlinJsonAdapterFactory` reflection.
 */
class GitHubDataSourceKeepRulesTest {
    private val source = File("src/main/java/com/sysadmindoc/callshield/data/remote/GitHubDataSource.kt").readText()

    @Test
    fun `every payload class Moshi reads uses compile-time codegen`() {
        val matches =
            Regex("""(@JsonClass\(generateAdapter\s*=\s*true\)\s+)?(?:private|internal)\s+data\s+class\s+(\w+)\(""")
                .findAll(source)
                .toList()
        val missing =
            matches
                .filter { it.groupValues[2] !in NOT_JSON && it.groupValues[1].isBlank() }
                .map { it.groupValues[2] }

        assertEquals(emptyList<String>(), missing)
        assertFalse("GitHubDataSource must not use reflective KotlinJsonAdapterFactory", "KotlinJsonAdapterFactory" in source)
    }

    private companion object {
        /** Built in code from constants, never parsed from JSON. */
        val NOT_JSON = setOf("RawFeedSpec", "FeedSource", "GitHubPin")
    }
}
