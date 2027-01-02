package com.sysadmindoc.callshield

import android.app.Activity
import android.content.ComponentCallbacks2
import android.net.Uri
import android.os.UserManager
import android.telecom.Call
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.CampaignDetector
import com.sysadmindoc.callshield.data.FakeFieldCipher
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamMLScorer
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.data.areacodes.NumberGeodata
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.remote.UrlSafetyChecker
import com.sysadmindoc.callshield.data.remote.UrlThreatCategory
import com.sysadmindoc.callshield.data.remote.UrlThreatResult
import com.sysadmindoc.callshield.data.remote.UrlThreatSource
import com.sysadmindoc.callshield.data.remote.UrlThreatVerdict
import com.sysadmindoc.callshield.data.repository.SpamRepositoryAdapter
import com.sysadmindoc.callshield.domain.usecase.CheckSpamUseCase
import com.sysadmindoc.callshield.service.CallShieldScreeningService
import com.sysadmindoc.callshield.service.RepeatedScreening
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCallScreeningService
import org.robolectric.shadows.ShadowUserManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallShieldAppMemoryTrimTest {
    private val app: CallShieldApp = ApplicationProvider.getApplicationContext()
    private val cipher = FakeFieldCipher()

    @Before
    fun setUp() {
        Shadow.extract<ShadowUserManager>(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        PrivateText.useCipherForTest(cipher)
        NumberGeodata.trimSharedCache()
        UrlSafetyChecker.clearCache()
    }

    @After
    fun tearDown() {
        PrivateText.useCipherForTest(null)
        NumberGeodata.trimSharedCache()
        UrlSafetyChecker.clearCache()
        UnknownCallWindow.shared.clear()
    }

    @Test
    fun `background trim does not eagerly instantiate uninitialized geodata or URL threat adapters`() {
        NumberGeodata.resetSharedForTests()
        assertFalse(NumberGeodata.hasSharedInstanceForTests())

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

        assertFalse(NumberGeodata.hasSharedInstanceForTests())
        assertFalse(UrlSafetyChecker.hasInitializedDefaultAdaptersForTests())
    }

    @Test
    fun `trim below UI hidden keeps UI geodata and private text caches warm`() {
        val geodata = NumberGeodata.get(app)
        assertEquals("Moscow", geodata.lookup("+74951234567", "en")?.place)
        val sealed = PrivateText.seal("Rosa")
        assertEquals("Rosa", PrivateText.open(sealed))

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN - 1)

        assertEquals(1, geodata.cachedChunkCountForTests())
        assertEquals(1, PrivateText.cachedEntryCountForTests())
    }

    @Test
    fun `trim at UI hidden releases geodata and private text caches and reloads cleanly`() {
        val geodata = NumberGeodata.get(app)
        assertEquals("Moscow", geodata.lookup("+74951234567", "en")?.place)
        val sealed = PrivateText.seal("Rosa")
        assertEquals("Rosa", PrivateText.open(sealed))
        assertEquals(1, geodata.cachedChunkCountForTests())
        assertEquals(1, PrivateText.cachedEntryCountForTests())

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        assertEquals(0, geodata.cachedChunkCountForTests())
        assertEquals(0, PrivateText.cachedEntryCountForTests())
        assertEquals("Moscow", geodata.lookup("+74951234567", "en")?.place)
        assertEquals("Rosa", PrivateText.open(sealed))
    }

    /** Android 18 keeps UI_HIDDEN back while call screening holds the process, so no trim callback arrives here. */
    @Test
    fun `closing the last screen releases the same caches, and rotating it doesn't`() {
        val geodata = NumberGeodata.get(app)

        fun fill() {
            assertEquals("Moscow", geodata.lookup("+74951234567", "en")?.place)
            assertEquals("Rosa", PrivateText.open(PrivateText.seal("Rosa")))
        }
        val first = Robolectric.buildActivity(Activity::class.java).setup()
        val second = Robolectric.buildActivity(Activity::class.java).setup()
        fill()

        second.pause().stop()
        assertEquals("another screen is still open", 1, geodata.cachedChunkCountForTests())

        first.recreate()
        assertEquals("rotated", 1, geodata.cachedChunkCountForTests())
        assertEquals("rotated", 1, PrivateText.cachedEntryCountForTests())

        first.pause().stop()
        assertEquals(0, geodata.cachedChunkCountForTests())
        assertEquals(0, PrivateText.cachedEntryCountForTests())
    }

    @Test
    fun `trim at background evicts URL threat cache while UI hidden retains it`() {
        UrlSafetyChecker.putThreatCacheEntryForTests(
            UrlThreatResult(
                source = UrlThreatSource.OPENPHISH,
                sourceVersion = "test",
                canonicalUrl = "https://phish.example/",
                verdict = UrlThreatVerdict.MALICIOUS,
                category = UrlThreatCategory.PHISHING,
                expiresAtMillis = System.currentTimeMillis() + 60_000L,
            ),
        )
        assertEquals(1, UrlSafetyChecker.cachedEntryCountForTests())

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(1, UrlSafetyChecker.cachedEntryCountForTests())

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0, UrlSafetyChecker.cachedEntryCountForTests())
    }

    @Test
    fun `background trim preserves hot-path screening caches and onScreenCall blocking`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val heuristics = SpamHeuristics()
        val fixture =
            IsolatedRepositoryFixture(
                app,
                checkerDependencies =
                    CheckerDependencies(
                        spamHeuristics = heuristics,
                        spamMLScorer = SpamMLScorer(),
                        campaignDetector = CampaignDetector(),
                    ),
            )
        try {
            val repo = fixture.repository
            val spamNumber = "+12125550191"
            runBlocking {
                repo.setBlockCalls(true)
                repo.setBlockUnknown(false)
                repo.setContactWhitelist(false)
                repo.setContactsOnly(false)
                repo.setHeuristics(false)
                repo.setMlScorer(false)
                repo.blockNumber(spamNumber, type = "test")
                repo.warmScreeningCaches()
            }
            assertTrue(repo.hasWarmScreeningCachesForTests())

            val geodata = NumberGeodata.get(app)
            assertEquals("Moscow", geodata.lookup("+74951234567", "en")?.place)

            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)

            assertEquals(0, geodata.cachedChunkCountForTests())
            assertTrue(repo.hasWarmScreeningCachesForTests())

            CallShieldScreeningService.repeats = RepeatedScreening()
            val service = Robolectric.setupService(CallShieldScreeningService::class.java)
            service.repo = repo
            service.checkSpam = CheckSpamUseCase(SpamRepositoryAdapter(repo))
            service.spamHeuristics = heuristics
            service.applicationScope = scope
            val shadowService: ShadowCallScreeningService = Shadow.extract(service)

            val details =
                ReflectionHelpers.callConstructor(Call.Details::class.java).also {
                    ReflectionHelpers.setField(it, "mHandle", Uri.parse("tel:$spamNumber"))
                    ReflectionHelpers.setField(it, "mCreationTimeMillis", 1_753_094_800_000L)
                    ReflectionHelpers.setField(it, "mCallDirection", Call.Details.DIRECTION_INCOMING)
                    ReflectionHelpers.setField(it, "mCallProperties", 0)
                }

            service.onScreenCall(details)

            val response =
                runBlocking {
                    withTimeout(5_000L) {
                        while (shadowService.lastRespondToCallInput.isEmpty) delay(10L)
                        shadowService.lastRespondToCallInput.get().callResponse
                    }
                }
            assertTrue(response.disallowCall)
            assertTrue(response.rejectCall)
        } finally {
            scope.cancel()
            fixture.close()
        }
    }
}
