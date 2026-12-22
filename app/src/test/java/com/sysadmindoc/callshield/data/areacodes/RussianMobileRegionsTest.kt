package com.sysadmindoc.callshield.data.areacodes

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.ui.oneLine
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
 * Reads the bundled assets/ru_mobile_regions.bin as the app does. The
 * expected regions are the register's own (phoneoperator's mobile.ts for the
 * register of 2026-12-14), and where the 2019 MTS copy of the register lists
 * the same range, it names the same region.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RussianMobileRegionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val regions = RussianMobileRegions { context.assets.open(RussianMobileRegions.ASSET_NAME) }
    private val geodata = NumberGeodata { context.assets.open(NumberGeodata.ASSET_NAME) }

    @After
    fun tearDown() {
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("")
        PhoneIdentityCanonicalizer.resetCacheForTests()
    }

    @Test
    fun `a +7 903 number shows its region beside its carrier`() {
        // MTS 2019: 903 100 00 00 to 903 199 99 99, "г. Москва и Московская область".
        val english = CallerPlaceLookup.describe(geodata, "+79031234567", "RU", "en", regions)
        assertEquals(NumberPlace("Город Москва, Московская область", "Beeline", 10), english)
        assertEquals("Город Москва, Московская область · Beeline", english?.oneLine(context.resources))

        val russian = CallerPlaceLookup.describe(geodata, "+79031234567", "RU", "ru", regions)
        assertEquals(NumberPlace("Город Москва, Московская область", "Билайн", 10), russian)
        // The phone's home region doesn't matter for a full number.
        assertEquals(english, CallerPlaceLookup.describe(geodata, "+79031234567", "US", "en", regions))
        assertEquals(english, CallerPlaceLookup.describe(geodata, "+79031234567", null, "en", regions))
    }

    @Test
    fun `each range names its own region up to its last number`() {
        // Both copies of the register end Moscow's range at 903 019 99 99 and start Saratov's next.
        assertEquals("Город Москва, Московская область", regions.region("+79030199999"))
        assertEquals("Саратовская область", regions.region("+79030200000"))
        assertEquals("Город Москва, Московская область", regions.region("+79161234567"))
        assertEquals("Краснодарский край", regions.region("+79184567890"))
        assertEquals("Кемеровская область - Кузбасс", regions.region("+79001050000"))
        // Separators don't matter, only the digits after the +.
        assertEquals("Город Москва, Московская область", regions.region(" +7 (903) 123-45-67"))
    }

    @Test
    fun `a city and its region read the same way whichever order the register wrote them`() {
        // The register writes this range "Московская область, Город Москва".
        assertEquals("Город Москва, Московская область", regions.region("+79010773499"))
        // MTS 2019 has this range as "Республика Крым и г. Севастополь".
        assertEquals("Город Севастополь, Республика Крым", regions.region("+79410100004"))
    }

    @Test
    fun `a range filed under the whole country or not given out has no region`() {
        // 954 101 00 00 to 954 101 99 99 is listed for "Российская Федерация".
        assertNull(regions.region("+79541010000"))
        // Nothing in the register covers these.
        assertNull(regions.region("+79401234567"))
        assertNull(regions.region("+79351234567"))
        assertNull(regions.region("+79721234567"))
        // With no region the geocoder's carrier still shows on its own.
        val nationwide = CallerPlaceLookup.describe(geodata, "+79541010000", "RU", "en", regions)
        assertNull(nationwide?.place)
        assertEquals(geodata.lookup("+79541010000", "en"), nationwide)
    }

    @Test
    fun `landline places stay the geocoder's`() {
        assertNull(regions.region("+74951234567"))
        val moscow = CallerPlaceLookup.describe(geodata, "+74951234567", "RU", "en", regions)
        assertEquals("Moscow", moscow?.place)
        assertEquals(geodata.lookup("+74951234567", "en"), moscow)
        assertEquals("Московская обл.", CallerPlaceLookup.describe(geodata, "+74951234567", "RU", "ru", regions)?.place)
        assertEquals("Краснодарский край", CallerPlaceLookup.describe(geodata, "+78619913378", "RU", "ru", regions)?.place)
        assertEquals("Krasnodar Territory", CallerPlaceLookup.describe(geodata, "+78619913378", "RU", "en", regions)?.place)
    }

    @Test
    fun `numbers outside +7 9xx get nothing from the register`() {
        // Kazakhstan shares +7; its mobiles start 7.
        assertNull(regions.region("+77012345678"))
        assertEquals(geodata.lookup("+77012345678", "en"), CallerPlaceLookup.describe(geodata, "+77012345678", "KZ", "en", regions))
        assertNull(regions.region("+390612345678"))
        assertNull(regions.region("+447400123456"))
        assertNull(regions.region("+19031234567"))
        assertEquals("London", CallerPlaceLookup.describe(geodata, "+442079460018", "GB", "en", regions)?.place)
        assertEquals("Los Angeles, CA", CallerPlaceLookup.describe(geodata, "+13105550123", "US", "en", regions)?.place)
        // Not E.164, or the wrong length.
        assertNull(regions.region("79031234567"))
        assertNull(regions.region("89031234567"))
        assertNull(regions.region("+7903123456"))
        assertNull(regions.region("+790312345678"))
        assertNull(regions.region("+7"))
        assertNull(regions.region(""))
    }

    @Test
    fun `a damaged file gives no region instead of crashing`() {
        assertNull(RussianMobileRegions { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }.region("+79031234567"))

        val bytes = context.assets.open(RussianMobileRegions.ASSET_NAME).use { it.readBytes() }
        assertNull(RussianMobileRegions { ByteArrayInputStream(bytes.copyOf(bytes.size / 2)) }.region("+79031234567"))
        assertNull(RussianMobileRegions { ByteArrayInputStream(bytes.copyOf(bytes.size - 1)) }.region("+79031234567"))
        // A changed byte inside the compressed table fails its checksum.
        val flipped = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }
        assertNull(RussianMobileRegions { ByteArrayInputStream(flipped) }.region("+79031234567"))
        // A later format is refused rather than misread.
        val newer = bytes.copyOf().also { it[4] = 2 }
        assertNull(RussianMobileRegions { ByteArrayInputStream(newer) }.region("+79031234567"))
        // Without the register the geocoder's answer stands.
        val broken = RussianMobileRegions { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
        assertEquals(NumberPlace(null, "Beeline", 0), CallerPlaceLookup.describe(geodata, "+79031234567", "RU", "en", broken))
    }

    @Test
    fun `lookups from several threads at once agree`() {
        val numbers = listOf("+79031234567", "+79030200000", "+79184567890", "+79541010000", "+74951234567", "+79410100004")
        val expected = numbers.map { regions.region(it) }
        val shared = RussianMobileRegions { context.assets.open(RussianMobileRegions.ASSET_NAME) }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val answers = (1..40).map { pool.submit(Callable { numbers.map { shared.region(it) } }) }
            answers.forEach { assertEquals(expected, it.get(30, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `the app's copy is shared and reaches the call screen's lookup`() {
        assertSame(RussianMobileRegions.get(context), RussianMobileRegions.get(context))
        shadowOf(context.getSystemService(TelephonyManager::class.java)).setSimCountryIso("ru")
        PhoneIdentityCanonicalizer.resetCacheForTests()

        val place = CallerPlaceLookup.describe(context, "8 903 123 45 67", "ru")
        assertEquals("Город Москва, Московская область", place?.place)
        assertEquals("Билайн", place?.carrier)
        assertEquals("Moscow", CallerPlaceLookup.describe(context, "+7 495 123-45-67", "en")?.place)
    }
}
