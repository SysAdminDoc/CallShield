package com.sysadmindoc.callshield.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tile keeps only an icon's transparency, so full-color artwork shows as a plain square. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileIconTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `every quick settings tile has a white icon with a see-through background`() {
        val tiles =
            context.packageManager
                .queryIntentServices(
                    Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName),
                    PackageManager.GET_META_DATA,
                ).map { it.serviceInfo }
        assertEquals(2, tiles.size)

        tiles.forEach { tile ->
            val icon = checkNotNull(ContextCompat.getDrawable(context, tile.icon))
            val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, SIZE, SIZE)
            icon.draw(Canvas(bitmap))
            val pixels = IntArray(SIZE * SIZE).also { bitmap.getPixels(it, 0, SIZE, 0, 0, SIZE, SIZE) }
            val solid = pixels.filter { Color.alpha(it) == OPAQUE }

            assertTrue("${tile.name} is empty", solid.size > pixels.size / 20)
            assertTrue("${tile.name} fills its square", solid.size < pixels.size / 2)
            assertTrue("${tile.name} isn't one color", solid.all { it == Color.WHITE })
        }
    }

    private companion object {
        const val SIZE = 96
        const val OPAQUE = 255
    }
}
