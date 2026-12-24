package com.sysadmindoc.callshield

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsCopyOnStartTest {
    @Test
    fun `a start copies both settings files once they settle`() {
        val app: CallShieldApp = ApplicationProvider.getApplicationContext()
        val folder = File(app.noBackupFilesDir, "settings-copies")

        val deadline = System.nanoTime() + WAIT_NS
        while (copies(folder).size < 2 && System.nanoTime() < deadline) Thread.sleep(100)

        assertEquals(
            setOf("callshield_prefs.preferences_pb.copy", "callshield_private_prefs.preferences_pb.copy"),
            copies(folder),
        )
    }

    private fun copies(folder: File): Set<String> = folder.list().orEmpty().filterTo(HashSet()) { it.endsWith(".copy") }

    private companion object {
        const val WAIT_NS = 30_000_000_000L
    }
}
