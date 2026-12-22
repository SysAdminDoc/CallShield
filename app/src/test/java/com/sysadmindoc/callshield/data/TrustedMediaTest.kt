package com.sysadmindoc.callshield.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * #60: a trusted number's photo and ring sound live in the app's own files,
 * the photo scaled down and stripped of its metadata, and both go once no
 * entry names them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrustedMediaTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val repository get() = fixture.repository

    @Before
    fun setUp() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("us")
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() {
        fixture.close()
        TrustedMedia.directory(context).deleteRecursively()
    }

    @Test
    fun `a photo is scaled to 512 on its long side and loses its metadata`() {
        val original = File(context.cacheDir, "camera-original.jpg")
        original.outputStream().use { out ->
            Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        ExifInterface(original.path).apply {
            setAttribute(ExifInterface.TAG_MAKE, "TestCam")
            saveAttributes()
        }
        assertEquals("the picture going in has metadata", "TestCam", ExifInterface(original.path).getAttribute(ExifInterface.TAG_MAKE))

        val name = TrustedMedia.importPhoto(context, offer("content://test/photo", original.readBytes()))

        val stored = checkNotNull(TrustedMedia.file(context, name))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(stored.path, bounds)
        assertEquals(512 to 384, bounds.outWidth to bounds.outHeight)
        assertNull(ExifInterface(stored.path).getAttribute(ExifInterface.TAG_MAKE))
        assertFalse(TrustedMedia.isRing(name))
        assertNotNull(TrustedMedia.loadPhoto(context, name))
    }

    @Test
    fun `something that isn't a picture isn't stored as a photo`() {
        assertFailure(TrustedMedia.Failure.UNREADABLE) {
            TrustedMedia.importPhoto(context, offer("content://test/not-a-photo", "hello".toByteArray()))
        }
        assertEquals(0, TrustedMedia.directory(context).listFiles()?.size ?: 0)
    }

    @Test
    fun `a ring sound is copied as it is under a name of its own`() {
        val sound = ByteArray(4_096) { (it % 251).toByte() }

        val name = TrustedMedia.importRing(context, offer("content://test/sound", sound))

        assertTrue(TrustedMedia.isRing(name))
        assertEquals("m4a", TrustedMedia.ringExtension(name))
        assertArrayEquals(sound, checkNotNull(TrustedMedia.file(context, name)).readBytes())
        val target = Uri.parse("content://test/saved-copy")
        val copy = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(target, copy)
        assertTrue(TrustedMedia.copyTo(context, name, target))
        assertArrayEquals(sound, copy.toByteArray())
    }

    @Test
    fun `a sound over 5 MB is turned away even when the provider doesn't give its size, and leaves nothing`() {
        assertFailure(TrustedMedia.Failure.TOO_BIG) {
            TrustedMedia.importRing(context, offer("content://test/long", ByteArray((TrustedMedia.MAX_RING_BYTES + 1).toInt())))
        }
        assertEquals(0, TrustedMedia.directory(context).listFiles()?.size ?: 0)
    }

    @Test
    fun `an empty sound file isn't taken`() {
        assertFailure(TrustedMedia.Failure.UNREADABLE) { TrustedMedia.importRing(context, offer("content://test/empty", ByteArray(0))) }
    }

    @Test
    fun `a name that isn't one of ours never reaches a file`() {
        val outside = File(context.filesDir, "keep.txt").apply { writeText("keep") }

        assertNull(TrustedMedia.file(context, "../keep.txt"))
        assertNull(TrustedMedia.file(context, "photo-missing.jpg"))
        TrustedMedia.delete(context, "../keep.txt")

        assertTrue(outside.exists())
    }

    @Test
    fun `the sweep deletes files no entry names, but not ones just written`() {
        val kept = TrustedMedia.importRing(context, offer("content://test/a", byteArrayOf(1)))
        val orphan = TrustedMedia.importRing(context, offer("content://test/b", byteArrayOf(2)))
        val now = System.currentTimeMillis()

        assertEquals("a file just written may not be linked yet", 0, TrustedMedia.deleteAllExcept(context, setOf(kept), now))
        assertEquals(1, TrustedMedia.deleteAllExcept(context, setOf(kept), now + TrustedMedia.SWEEP_GRACE_MS + 1_000L))

        assertNotNull(TrustedMedia.file(context, kept))
        assertNull(TrustedMedia.file(context, orphan))
    }

    @Test
    fun `a new photo hands back the old one, and a gone entry hands back nothing`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER)
            val id = entry().id

            assertEquals("", repository.setWhitelistPhoto(id, PHOTO_A))
            assertEquals(PHOTO_A, repository.setWhitelistPhoto(id, PHOTO_B))
            assertEquals(PHOTO_B, repository.setWhitelistPhoto(id, ""))
            assertNull(repository.setWhitelistPhoto(id + 99, PHOTO_A))
            assertEquals("", repository.setWhitelistRing(id, "ring-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6c.mp3"))
        }

    @Test
    fun `removing a trusted number keeps its files through Undo, and the sweep after takes them`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER)
            val ring = TrustedMedia.importRing(context, offer("content://test/ring", byteArrayOf(7, 7, 7)))
            val photo = TrustedMedia.importRing(context, offer("content://test/other", byteArrayOf(8)))
            repository.setWhitelistRing(entry().id, ring)
            repository.setWhitelistPhoto(entry().id, photo)
            ageAll()
            val linked = entry()

            repository.removeFromWhitelist(linked)
            // The Undo window: nothing is swept yet, so Undo gets the files back too.
            repository.restoreWhitelistEntry(linked)
            assertEquals(0, repository.forgetUnusedTrustedMedia())
            assertNotNull(TrustedMedia.file(context, ring))

            repository.removeFromWhitelist(entry())
            assertEquals(2, repository.forgetUnusedTrustedMedia())
            assertNull(TrustedMedia.file(context, ring))
            assertNull(TrustedMedia.file(context, photo))
        }

    /** Remove Rosa, then Ann: Rosa's Undo ending took Ann's photo while Ann's Undo was still up. */
    @Test
    fun `an Undo that ends deletes only its own entry's files`() =
        runBlocking {
            repository.addToWhitelist(CAREGIVER)
            repository.addToWhitelist(OTHER)
            val hers = TrustedMedia.importRing(context, offer("content://test/hers", byteArrayOf(1)))
            val other = TrustedMedia.importRing(context, offer("content://test/his", byteArrayOf(2)))
            repository.setWhitelistRing(entry().id, hers)
            repository.setWhitelistRing(entry(OTHER).id, other)
            ageAll()
            val removed = entry()
            val waiting = entry(OTHER)
            repository.removeFromWhitelist(removed)
            repository.removeFromWhitelist(waiting)

            repository.forgetTrustedMediaOf(listOf(removed))

            assertNull(TrustedMedia.file(context, hers))
            assertNotNull("the second removal can still be undone", TrustedMedia.file(context, other))

            // Undone, then its own window ends: an entry names the file again.
            repository.restoreWhitelistEntry(waiting)
            repository.forgetTrustedMediaOf(listOf(waiting))
            assertNotNull(TrustedMedia.file(context, other))
        }

    /** #53: own attention sounds share the folder, and no trusted entry names them. */
    @Test
    fun `the sweep leaves the sounds added for Senior care alone until they're removed`() =
        runBlocking {
            val sound = TrustedMedia.importRing(context, offer("content://test/bell", byteArrayOf(5)))
            repository.updateSeniorCare { it.copy(ownSounds = listOf(OwnSound(sound, "Bell", picked = false))) }
            ageAll()

            assertEquals(0, repository.forgetUnusedTrustedMedia())
            assertNotNull(TrustedMedia.file(context, sound))

            repository.updateSeniorCare { it.copy(ownSounds = emptyList()) }
            assertEquals(1, repository.forgetUnusedTrustedMedia())
            assertNull(TrustedMedia.file(context, sound))
        }

    private fun offer(
        uri: String,
        bytes: ByteArray,
    ): Uri =
        Uri.parse(uri).also { parsed ->
            shadowOf(context.contentResolver).registerInputStreamSupplier(parsed) { ByteArrayInputStream(bytes) }
        }

    /** Files older than the sweep's grace, as a removal some time after the import finds them. */
    private fun ageAll() {
        val old = System.currentTimeMillis() - TrustedMedia.SWEEP_GRACE_MS * 2
        TrustedMedia.directory(context).listFiles()?.forEach { it.setLastModified(old) }
    }

    private suspend fun entry(number: String = CAREGIVER) =
        fixture.dao
            .getAllWhitelist()
            .first()
            .single { it.number == number }

    private fun assertFailure(
        expected: TrustedMedia.Failure,
        block: () -> Unit,
    ) {
        try {
            block()
            fail("expected $expected")
        } catch (e: TrustedMedia.ImportException) {
            assertEquals(expected, e.failure)
        }
    }

    private companion object {
        const val CAREGIVER = "+12125550101"
        const val OTHER = "+12125550102"
        const val PHOTO_A = "photo-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6b.jpg"
        const val PHOTO_B = "photo-1b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6b.jpg"
    }
}
