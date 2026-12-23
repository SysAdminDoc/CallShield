package com.sysadmindoc.callshield.service.senior

import android.app.Application
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.AttentionRotation
import com.sysadmindoc.callshield.data.AttentionSound
import com.sysadmindoc.callshield.data.OwnSound
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.data.TrustedMedia
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** #53: the attention sound a ring gets, the Play button in Settings, and saving one as a ringtone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AttentionPlayerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings =
        SeniorCareSettings(
            enabled = true,
            attentionSound = true,
            attentionSounds = setOf("twin_bell", "horn", "sonar"),
            attentionRotation = AttentionRotation.EACH_CALL,
        )
    private val lastPlayed: String?
        get() = context.getSharedPreferences("senior_attention_sound", Context.MODE_PRIVATE).getString("last", null)

    @Before
    fun setUp() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(3_000, 0) }
    }

    @After
    fun tearDown() {
        TrustedMedia.directory(context).deleteRecursively()
    }

    @Test
    fun `each call that plays one moves on to the next`() {
        val played =
            List(4) {
                ring(settings)
                lastPlayed
            }

        assertEquals(listOf("twin_bell", "horn", "sonar", "twin_bell"), played)
    }

    @Test
    fun `a ring that never got to its attention sound doesn't use up a turn`() {
        ring(settings)
        AttentionPlayer.forRing(context, settings)?.release()

        ring(settings)

        assertEquals("horn", lastPlayed)
    }

    @Test
    fun `an own sound whose file is gone is passed over`() {
        val own = settings.copy(attentionSounds = setOf("horn"), ownSounds = listOf(OwnSound("ring-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6c.mp3", "Gone")))

        ring(own)
        ring(own)

        assertEquals("horn", lastPlayed)
        assertNull(AttentionPlayer.forRing(context, own.copy(attentionSounds = emptySet())))
        assertNull(AttentionPlayer.forRing(context, settings.copy(attentionSound = false)))
    }

    @Test
    fun `every built-in sound and an own file play to the end`() {
        val bytes = Uri.parse("content://test/bell")
        shadowOf(context.contentResolver).registerInputStreamSupplier(bytes) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        val own = TrustedMedia.importRing(context, bytes)
        val preview = AttentionPreview(context)

        (AttentionSound.entries.map { it.id } + own).forEach { id ->
            var done: Boolean? = null
            assertEquals(id, AttentionPreview.Start.PLAYING, preview.play(id, SoundTuning()) { done = it })
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertEquals(id, true, done)
        }
        assertEquals(AttentionPreview.Start.UNREADABLE, preview.play("ring-0b4d2c55-7f3e-4b7a-9a59-1c2d3e4f5a6c.mp3", SoundTuning()) {})
    }

    @Test
    fun `Play says so instead of playing nothing on silent`() {
        context.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_VIBRATE

        assertEquals(AttentionPreview.Start.RINGER_OFF, AttentionPreview(context).play("horn", SoundTuning()) {})
    }

    @Test
    fun `turned down below zero a sound plays at a lower volume`() {
        var player: ShadowMediaPlayer? = null
        ShadowMediaPlayer.setCreateListener { _, shadow -> player = shadow }
        try {
            ring(settings)
            // The shadow holds 0 until setVolume is called; a real player starts at full.
            assertEquals("the boost leaves the player's own volume alone", 0f, checkNotNull(player).leftVolume, 0f)

            ring(settings.copy(soundGainDb = -6))
            assertEquals(0.501f, checkNotNull(player).leftVolume, 0.001f)
            assertEquals(0.501f, checkNotNull(player).rightVolume, 0.001f)
        } finally {
            ShadowMediaPlayer.setCreateListener(null)
        }
    }

    @Test
    fun `saving a sound twice leaves one ringtone`() {
        val media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        val file = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(media.uri(1), file)

        assertTrue(RingtoneSaver.save(context, AttentionSound.HORN))
        assertTrue(RingtoneSaver.save(context, AttentionSound.HORN))

        val row = media.rows.values.single()
        assertEquals("CallShield Horn.ogg", row.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals("Ringtones/", row.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals(true, row.getAsBoolean(MediaStore.Audio.AudioColumns.IS_RINGTONE))
        assertEquals("finished, so the phone lists it", 0, row.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        val shipped = context.resources.openRawResource(AttentionSound.HORN.sound).use { it.readBytes() }
        assertArrayEquals(shipped, file.toByteArray())
    }

    @Test
    fun `a double tap on save leaves one ringtone`() {
        val media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        for (id in 1L..2L) shadowOf(context.contentResolver).registerOutputStream(media.uri(id), ByteArrayOutputStream())
        // Both looking before either has added its row is what made two.
        val bothLooking = CyclicBarrier(2)
        media.onQuery = { runCatching { bothLooking.await(2, TimeUnit.SECONDS) } }

        val saved = AtomicInteger()
        val taps = List(2) { thread { if (RingtoneSaver.save(context, AttentionSound.HORN)) saved.incrementAndGet() } }
        taps.forEach { it.join(20_000) }

        assertEquals("both say it's saved", 2, saved.get())
        assertEquals(1, media.rows.size)
    }

    @Test
    fun `a ringtone that couldn't be written doesn't stay half there`() {
        val media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        shadowOf(context.contentResolver).registerOutputStream(
            media.uri(1),
            object : OutputStream() {
                override fun write(b: Int): Unit = throw IOException("No space left")
            },
        )

        assertFalse(RingtoneSaver.save(context, AttentionSound.SONAR))

        assertTrue(media.rows.isEmpty())
    }

    private fun ring(settings: SeniorCareSettings) {
        val sound = checkNotNull(AttentionPlayer.forRing(context, settings))
        sound.play {}
        sound.release()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The phone's media library, as far as one app's own ringtones go. */
    class FakeMedia : ContentProvider() {
        val rows = linkedMapOf<Long, ContentValues>()
        var onQuery: () -> Unit = {}
        private var last = 0L

        fun uri(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), id)

        override fun onCreate() = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            last++
            rows[last] = ContentValues(values)
            return uri(last)
        }

        override fun query(
            uri: Uri,
            projection: Array<String>?,
            selection: String?,
            selectionArgs: Array<String>?,
            sortOrder: String?,
        ): Cursor {
            val (name, folder) = checkNotNull(selectionArgs)
            val cursor = MatrixCursor(arrayOf(MediaStore.MediaColumns._ID))
            rows
                .filterValues {
                    it.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) == name && it.getAsString(MediaStore.MediaColumns.RELATIVE_PATH) == folder
                }.keys
                .forEach { cursor.addRow(arrayOf<Any>(it)) }
            onQuery()
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<String>?,
        ): Int {
            rows.getValue(ContentUris.parseId(uri)).putAll(values)
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<String>?,
        ): Int = if (rows.remove(ContentUris.parseId(uri)) != null) 1 else 0

        override fun getType(uri: Uri): String? = null
    }
}
