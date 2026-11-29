package com.unified.health.driver.huawei.auth

import com.unified.health.core.ble.driver.AuthenticationException
import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.UnsupportedDeviceException
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_NOTIFY
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_WRITE
import com.unified.health.core.ble.pairing.PairingCodeRequester
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.model.PairingCodeRequest
import com.unified.health.core.model.WearableVendor
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.core.testing.characteristic
import com.unified.health.driver.huawei.HuaweiSession
import com.unified.health.driver.huawei.HuaweiUuids
import com.unified.health.driver.huawei.codec.FrameCodec
import com.unified.health.driver.huawei.codec.FrameReassembler
import com.unified.health.driver.huawei.codec.HuaweiCommand
import com.unified.health.driver.huawei.codec.LinkParameters
import com.unified.health.driver.huawei.transport.TransportTimeouts
import com.unified.health.secret.api.HuaweiAuthRequest
import com.unified.health.secret.api.HuaweiAuthResult
import com.unified.health.secret.api.HuaweiChannel
import com.unified.health.secret.api.SecretAuth
import com.unified.health.secret.api.SecretAuthCapability
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The one-line `HuaweiAuthDiag` contract (mode/path mapping and exact format), the per-mode
 * unsupported-auth messages, and the guarantee that one connect attempt logs exactly one line.
 */
class HuaweiAuthDiagnosticTest {

    // --- mode --------------------------------------------------------------------------------

    @Test
    fun `modeFor maps every auth type to the documented mode`() {
        for (authType in 0..0xFF) {
            val expected = when (authType) {
                4 -> "HICHAIN3"
                1, 3 -> "HICHAIN"
                2, 8 -> "HICHAIN_LITE"
                else -> "LEGACY_HMAC"
            }
            assertEquals("authType=$authType", expected, modeFor(authVersion = 3, authType = authType))
            // NONE exists only for the vendor's authVersion 0 skip branch; the type is irrelevant.
            assertEquals("authVersion=0 authType=$authType", "NONE", modeFor(authVersion = 0, authType = authType))
        }
        // The full 16-bit auth version the watch can report keeps the same TLV 7 mapping.
        assertEquals("HICHAIN3", modeFor(authVersion = 0x0300, authType = 4))
    }

    // --- path --------------------------------------------------------------------------------

    @Test
    fun `pathFor prefers skip over sealed over vendor auth over unsupported`() {
        assertEquals(
            HuaweiAuthPath.SKIP_AUTH,
            pathFor(authVersion = 0, sealedSelected = true, vendorAuthenticatorSelected = true),
        )
        assertEquals(
            HuaweiAuthPath.SEALED,
            pathFor(authVersion = 3, sealedSelected = true, vendorAuthenticatorSelected = true),
        )
        assertEquals(
            HuaweiAuthPath.VENDOR_AUTH,
            pathFor(authVersion = 3, sealedSelected = false, vendorAuthenticatorSelected = true),
        )
        assertEquals(
            HuaweiAuthPath.UNSUPPORTED,
            pathFor(authVersion = 3, sealedSelected = false, vendorAuthenticatorSelected = false),
        )
    }

    // --- line format -------------------------------------------------------------------------

    @Test
    fun `authDiagnosticLine renders the exact greppable format`() {
        assertEquals(
            "HuaweiAuthDiag authVersion=0x0003 authType=4 bondStatus=2 encryption=1 mode=HICHAIN3 path=sealed impl=sealed-x",
            authDiagnosticLine(
                link(authVersion = 3, authType = 4, bondStatus = 2, encryptionMethod = 1),
                HuaweiAuthPath.SEALED,
                "sealed-x",
            ),
        )
        assertEquals(
            "HuaweiAuthDiag authVersion=0x0000 authType=4 bondStatus=null encryption=0 mode=NONE path=skip-auth",
            authDiagnosticLine(link(authVersion = 0, authType = 4), HuaweiAuthPath.SKIP_AUTH),
        )
        // An implementation id is only printed for the sealed path, never for vendor debug auth.
        assertEquals(
            "HuaweiAuthDiag authVersion=0x0003 authType=2 bondStatus=null encryption=0 mode=HICHAIN_LITE path=vendor-auth",
            authDiagnosticLine(link(authType = 2), HuaweiAuthPath.VENDOR_AUTH, "ignored"),
        )
    }

    // --- per-mode error messages -------------------------------------------------------------

    @Test
    fun `unsupported auth messages name the missing vendor material per mode`() {
        val legacy = unsupportedAuthMessage(link(authType = 0))
        assertTrue(legacy, legacy.startsWith("This watch uses Huawei's legacy HMAC app authentication."))
        assertTrue(legacy, legacy.contains("white-box crypto"))
        assertTrue(legacy, legacy.contains("will not extract or embed"))
        assertTrue(legacy, legacy.endsWith("Use Huawei Health + Health Connect for this watch."))
        assertEquals("every non-HiChain type falls back to legacy HMAC", legacy, unsupportedAuthMessage(link(authType = 5)))

        val hiChainLite = unsupportedAuthMessage(link(authType = 2))
        assertTrue(hiChainLite, hiChainLite.startsWith("This watch uses HiChainLite (PIN)."))
        assertTrue(hiChainLite, hiChainLite.contains("the PIN alone is not enough"))
        assertTrue(hiChainLite, hiChainLite.contains("Huawei's white-box CAK"))
        assertEquals("type 8 is also HiChainLite", hiChainLite, unsupportedAuthMessage(link(authType = 8)))

        val hiChain = unsupportedAuthMessage(link(authType = 3))
        assertTrue(hiChain, hiChain.startsWith("This watch uses Huawei HiChain,"))
        assertTrue(hiChain, hiChain.contains("EMUI deviceauth system service"))
        assertTrue(hiChain, hiChain.contains("signature/permission-gated"))
        assertEquals("type 1 is also HiChain", hiChain, unsupportedAuthMessage(link(authType = 1)))

        val hiChain3 = unsupportedAuthMessage(link(authType = 4))
        assertTrue(hiChain3, hiChain3.startsWith("This watch uses Huawei HiChain3."))
        assertTrue(hiChain3, hiChain3.contains("clean-room PIN-based implementation is required"))
        assertTrue(hiChain3, hiChain3.contains("not enabled in this build"))

        // TLV 9 = 2 (lost bond keys) appends the unpair hint to whichever message applies.
        val keyMissing = unsupportedAuthMessage(link(authType = 2, bondStatus = 2))
        assertEquals(hiChainLite + KEY_MISS_HINT, keyMissing)
        assertTrue(keyMissing, keyMissing.endsWith("unpair it in Android Bluetooth settings."))
        assertFalse("no hint when the watch reports no bond key loss", hiChainLite.contains("lost bond keys"))
    }

    // --- one line per connect ----------------------------------------------------------------

    @Test
    fun `one connect attempt logs exactly one diag line for sealed auth`() = runTest {
        val lines = mutableListOf<String>()
        val sealed = object : SecretAuth {
            override val vendors = setOf(WearableVendor.HUAWEI)
            override val implementationId = "sealed-test"
            override val capabilities = setOf(SecretAuthCapability.HUAWEI_HICHAIN3)

            override suspend fun huaweiAuth(channel: HuaweiChannel, request: HuaweiAuthRequest): HuaweiAuthResult {
                // The summary must be on record before any auth exchange starts.
                assertEquals(1, lines.size)
                assertTrue(lines.single().startsWith("HuaweiAuthDiag"))
                throw AuthenticationException("stop after the diagnostic")
            }
        }
        val gatt = gattThatAnswers(linkResponse(authVersion = 3, authType = 4))

        try {
            openCapturing(gatt, sealedAuths = setOf(sealed)) { lines += it }
            throw AssertionError("Expected AuthenticationException")
        } catch (e: AuthenticationException) {
            assertEquals("stop after the diagnostic", e.message)
        }

        assertEquals(
            listOf(
                "HuaweiAuthDiag authVersion=0x0003 authType=4 bondStatus=null encryption=0 mode=HICHAIN3 path=sealed impl=sealed-test",
            ),
            lines,
        )
    }

    @Test
    fun `unsupported connect logs one diag line before the per-mode failure`() = runTest {
        val lines = mutableListOf<String>()
        val gatt = gattThatAnswers(linkResponse(authVersion = 0x0300, authType = 9, bondStatus = 2, encryptionMethod = 1))

        try {
            openCapturing(gatt) { lines += it }
            throw AssertionError("Expected UnsupportedDeviceException")
        } catch (e: UnsupportedDeviceException) {
            assertEquals(
                unsupportedAuthMessage(link(authVersion = 0x0300, authType = 9, bondStatus = 2, encryptionMethod = 1)),
                e.message,
            )
        }

        assertEquals(
            listOf(
                "HuaweiAuthDiag authVersion=0x0300 authType=9 bondStatus=2 encryption=1 mode=LEGACY_HMAC path=unsupported",
            ),
            lines,
        )
    }

    @Test
    fun `authVersion 0 connect logs one diag line with mode NONE and path skip-auth`() = runTest {
        val lines = mutableListOf<String>()
        // The minimal watch answers only 0x0101; the clear-text handshake then times out. The diag
        // line is emitted before that, so it must still be exactly the skip-auth line.
        val gatt = gattThatAnswers(linkResponse(authVersion = 0, authType = 4))

        try {
            openCapturing(gatt) { lines += it }
            throw AssertionError("Expected a handshake timeout")
        } catch (_: WearableProtocolException) {
            // Expected: no 0x0107 reply was scripted.
        }

        assertEquals(
            listOf("HuaweiAuthDiag authVersion=0x0000 authType=4 bondStatus=null encryption=0 mode=NONE path=skip-auth"),
            lines,
        )
    }

    // --- helpers -----------------------------------------------------------------------------

    private suspend fun TestScope.openCapturing(
        gatt: FakeGattClient,
        authenticators: Set<HuaweiAuthenticator> = emptySet(),
        sealedAuths: Set<SecretAuth> = emptySet(),
        diagnostics: HuaweiAuthDiagnosticSink,
    ): HuaweiSession = HuaweiSession.open(
        gatt = gatt,
        context = CONTEXT,
        authenticators = authenticators,
        sealedAuths = sealedAuths,
        pairingCodes = NoPairingCodes,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = CLOCK,
        timeouts = TransportTimeouts(),
        diagnostics = diagnostics,
    )

    /** Minimal watch: reassembles writes and answers the 0x0101 request, nothing else. */
    private fun gattThatAnswers(linkResponse: ByteArray): FakeGattClient {
        val gatt = FakeGattClient(listOf(write, notify))
        val reassembler = FrameReassembler()
        gatt.onWrite = { _, value ->
            for (event in reassembler.feed(value)) {
                val command = HuaweiCommand.decode((event as FrameReassembler.Event.Payload).bytes)
                if (command.tag == LinkParameters.request().tag) {
                    for (frame in FrameCodec.encode(linkResponse, maxFrame = 64)) {
                        frame.toList().chunked(20).forEach { gatt.notify(notify, it.toByteArray()) }
                    }
                }
            }
        }
        return gatt
    }

    /** 0x0101 reply: frame sizes 64/244, interval 10, TLV 5 version + RandA, TLV 7 auth type. */
    private fun linkResponse(
        authVersion: Int,
        authType: Int,
        bondStatus: Int? = null,
        encryptionMethod: Int = 0,
    ): ByteArray {
        val hex = buildString {
            append("0101 02020040 030200f4 04010a 0512 %04x%s 0701%02x".format(authVersion, RAND_A, authType))
            if (bondStatus != null) append(" 0901%02x".format(bondStatus))
            if (encryptionMethod != 0) append(" 0c01%02x".format(encryptionMethod))
        }
        return hex.replace(" ", "").hexToBytes()
    }

    private fun link(
        authVersion: Int = 3,
        authType: Int = 2,
        bondStatus: Int? = null,
        encryptionMethod: Int = 0,
    ): LinkParameters = LinkParameters(
        maxFrameSize = 64,
        singleFrameSize = 244,
        intervalMs = 10,
        authVersion = authVersion,
        randA = RAND_A.hexToBytes(),
        authType = authType,
        authKeyInfoFlag = null,
        bondStatus = bondStatus,
        encryptionMethod = encryptionMethod,
        singleFrameSizeDevice = null,
        raw = emptyList(),
    )

    private object NoPairingCodes : PairingCodeRequester {
        override suspend fun requestCode(request: PairingCodeRequest): String? = null
    }

    private companion object {
        val write = characteristic(HuaweiUuids.SERVICE, HuaweiUuids.WRITE, PROPERTY_WRITE)
        val notify = characteristic(HuaweiUuids.SERVICE, HuaweiUuids.NOTIFY, PROPERTY_NOTIFY)
        val CONTEXT = SessionContext("AA:BB:CC:DD:EE:FF", credentials = { null })
        val CLOCK: Clock = Clock.fixed(Instant.ofEpochSecond(0x65000000), ZoneOffset.UTC)
        val RAND_A = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"
    }
}
