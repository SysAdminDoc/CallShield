package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test
    fun `newer release is offered`() {
        assertEquals(AppUpdateStatus.UPDATE_AVAILABLE, AppUpdateChecker.evaluate("1.7.33", "v1.8.0"))
    }

    @Test
    fun `same release is current`() {
        assertEquals(AppUpdateStatus.UP_TO_DATE, AppUpdateChecker.evaluate("1.7.33", "1.7.33"))
        assertEquals(AppUpdateStatus.UP_TO_DATE, AppUpdateChecker.evaluate("1.7.33-qa", "v1.7.33"))
    }

    @Test
    fun `installed version ahead is not downgraded`() {
        assertEquals(AppUpdateStatus.INSTALLED_NEWER, AppUpdateChecker.evaluate("1.8.0", "v1.7.33"))
    }

    @Test
    fun `malformed release tags are rejected`() {
        assertEquals(AppUpdateStatus.MALFORMED_RELEASE, AppUpdateChecker.evaluate("1.7.33", "release-1.8.0"))
        assertEquals(AppUpdateStatus.MALFORMED_RELEASE, AppUpdateChecker.evaluate("debug", "1.8.0"))
    }

    @Test
    fun `a failed check in between doesn't announce the same version twice`() {
        val release = AppUpdateRelease("v1.17.0", "https://example.test/v1.17.0")
        val first = AppUpdateState.fromRelease("1.16.0", release)
        val failed = first.failed(checkedAt = 5L)
        val again = AppUpdateState.fromRelease("1.16.0", release)

        assertTrue(first.announcesAfter(AppUpdateState()))
        assertFalse(failed.announcesAfter(first))
        assertEquals(AppUpdateStatus.UNAVAILABLE, failed.status)
        assertEquals(5L, failed.checkedAt)
        assertFalse(again.announcesAfter(failed))
        assertTrue(AppUpdateState.fromRelease("1.16.0", release.copy(tagName = "v1.18.0")).announcesAfter(failed))
    }

    @Test
    fun `state preserves release links and update availability`() {
        val state =
            AppUpdateState.fromRelease(
                currentVersion = "1.7.33",
                release =
                    AppUpdateRelease(
                        tagName = "v1.8.0",
                        htmlUrl = "https://github.com/SysAdminDoc/CallShield/releases/tag/v1.8.0",
                        checksumUrl = "https://github.com/SysAdminDoc/CallShield/releases/download/v1.8.0/CallShield.apk.sha256",
                    ),
                checkedAt = 123L,
            )

        assertTrue(state.updateAvailable)
        assertEquals("v1.8.0", state.latestTag)
        assertEquals(123L, state.checkedAt)
        assertFalse(state.releaseUrl.isNullOrBlank())
        assertFalse(state.checksumUrl.isNullOrBlank())
    }
}
