package com.sysadmindoc.callshield.data.areacodes

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reads the bundled assets/number_geodata.bin as the app does. The expected
 * names are libphonenumber's own (phonenumbers 9.0.42's geocoder and carrier
 * answers for the same numbers).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NumberGeodataTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val geodata = NumberGeodata { context.assets.open(NumberGeodata.ASSET_NAME) }

    @After
    fun tearDown() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `a Moscow number names Moscow`() {
        val place = geodata.lookup("+74951234567", "en")

        assertEquals("Moscow", place?.place)
        assertNull(place?.carrier)
    }

    @Test
    fun `a Russian mobile names the carrier its range was given to`() {
        val place = geodata.lookup("+79031234567", "en")

        assertEquals("Beeline", place?.carrier)
        assertNull("the geocoder has only the country for this range", place?.place)
    }

    @Test
    fun `a London number names London`() {
        assertEquals("London", geodata.lookup("+442079460018", "en")?.place)
        assertEquals("Three", geodata.lookup("+447400123456", "en")?.carrier)
    }

    @Test
    fun `a US number names its city`() {
        val place = geodata.lookup("+12012241234", "en")

        assertEquals("Fort Lee, NJ", place?.place)
        assertEquals(6, place?.placeDigits)
    }

    @Test
    fun `a number the data doesn't cover has no place`() {
        // International freephone: a calling code with nothing in it.
        assertNull(geodata.lookup("+80012345678", "en"))
        // A real country's range the data names nothing for.
        assertNull(geodata.lookup("+79161234567", "en"))
        // Not E.164, or too short to be a number.
        assertNull(geodata.lookup("74951234567", "en"))
        assertNull(geodata.lookup("+7", "en"))
        assertNull(geodata.lookup("", "en"))
    }

    @Test
    fun `Russian names are used when the language is Russian`() {
        assertEquals("Московская обл.", geodata.lookup("+74951234567", "ru")?.place)
        assertEquals("Краснодарский край", geodata.lookup("+78619913378", "ru")?.place)
        assertEquals("Билайн", geodata.lookup("+79031234567", "ru")?.carrier)
        // No Russian name for London, so the English one.
        assertEquals("London", geodata.lookup("+442079460018", "ru")?.place)
        // Only English and Russian are bundled; anything else reads English.
        assertEquals("Moscow", geodata.lookup("+74951234567", "es")?.place)
        assertEquals("Krasnodar Territory", geodata.lookup("+78619913378", "zh")?.place)
        // The language may come in upper case.
        assertEquals("Московская обл.", geodata.lookup("+74951234567", "RU")?.place)
    }

    @Test
    fun `answers stay right after the chunk cache turns over`() {
        val numbers = listOf("+74951234567", "+442079460018", "+12012241234", "+380441234567", "+77012345678", "+74951234567", "+12012241234")
        val expected = listOf("Moscow", "London", "Fort Lee, NJ", "Kyiv city", null, "Moscow", "Fort Lee, NJ")

        assertEquals(expected, numbers.map { geodata.lookup(it, "en")?.place })
        assertEquals("Kcell/Activ", geodata.lookup("+77012345678", "en")?.carrier)
    }

    @Test
    fun `lookups from several threads at once agree`() {
        val numbers = listOf("+74951234567", "+442079460018", "+12012241234", "+380441234567", "+79031234567")
        val single = numbers.map { geodata.lookup(it, "ru") }
        val shared = NumberGeodata { context.assets.open(NumberGeodata.ASSET_NAME) }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val answers = (1..40).map { pool.submit(Callable { numbers.map { shared.lookup(it, "ru") } }) }
            answers.forEach { assertEquals(single, it.get(30, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a damaged file gives no place instead of crashing`() {
        val damaged = NumberGeodata { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        assertNull(damaged.lookup("+74951234567", "en"))

        val bytes = context.assets.open(NumberGeodata.ASSET_NAME).use { it.readBytes() }
        val truncated = NumberGeodata { ByteArrayInputStream(bytes.copyOf(bytes.size / 2)) }
        // Whichever chunk falls past the cut can't be read; nothing throws.
        listOf("+74951234567", "+442079460018", "+12012241234", "+380441234567", "+998712345678").forEach { truncated.lookup(it, "en") }
    }

    @Test
    fun `the app's copy is shared`() {
        assertSame(NumberGeodata.get(context), NumberGeodata.get(context))
        assertEquals("Moscow", NumberGeodata.get(context).lookup("+74951234567", "en")?.place)
    }

    @Test
    fun `North America keeps the area code table unless the geocoder names a city`() {
        // The geocoder only says "California" for this prefix.
        assertEquals("Los Angeles, CA", CallerPlaceLookup.describe(geodata, "+13105550123", "US", "en")?.place)
        // It names the area code's state alone.
        assertEquals("New York, NY", CallerPlaceLookup.describe(geodata, "+12125550101", "US", "en")?.place)
        // A city inside the area code says more than the table's "Jersey City, NJ".
        assertEquals("Fort Lee, NJ", CallerPlaceLookup.describe(geodata, "+12012241234", "US", "en")?.place)
        // A national number the table knows, with no home region to read it by.
        assertEquals(NumberPlace("New York, NY", null), CallerPlaceLookup.describe(geodata, "2125550101", null, "en"))
        // A national number on a phone outside +1 isn't North American.
        assertNull(CallerPlaceLookup.describe(geodata, "2125550101", "RU", "en"))
    }

    @Test
    fun `a number typed the Russian way finds its region on a Russian phone`() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("ru")
        PhoneIdentityCanonicalizer.resetCacheForTests()

        assertEquals("Краснодарский край", CallerPlaceLookup.describe(context, "8 (861) 991-33-78", "ru")?.place)
        assertEquals("Moscow", CallerPlaceLookup.describe(context, "+7 495 123-45-67", "en")?.place)
        assertEquals("Билайн", CallerPlaceLookup.describe(context, "8 903 123 45 67", "ru")?.carrier)
    }
}
