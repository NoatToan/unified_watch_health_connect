package com.unified.health.driver.huawei.auth

import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.pairing.PairingCodeRequester
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.model.PairingCodeRequest
import com.unified.health.core.model.WearableVendor
import com.unified.health.driver.huawei.codec.CipherMode
import com.unified.health.driver.huawei.codec.HuaweiCommand
import com.unified.health.driver.huawei.codec.LinkParameters
import com.unified.health.driver.huawei.codec.Tlv
import com.unified.health.driver.huawei.codec.TlvCodec
import com.unified.health.driver.huawei.transport.HuaweiCommandChannel
import com.unified.health.secret.api.HuaweiAuthResult
import com.unified.health.secret.api.SecretAuth
import com.unified.health.secret.api.SecretAuthCapability
import com.unified.health.secret.api.SecretCipherMode
import com.unified.health.secret.api.select
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SecretAuthBridgeTest {

    // --- capability mapping ------------------------------------------------------------------

    @Test
    fun `capabilityFor maps TLV 7 to the sealed capabilities for every value`() {
        for (authType in 0..0xFF) {
            val expected = when (authType) {
                1, 3 -> SecretAuthCapability.HUAWEI_HICHAIN
                2, 8 -> SecretAuthCapability.HUAWEI_HICHAIN_LITE
                4 -> SecretAuthCapability.HUAWEI_HICHAIN3
                else -> null
            }
            assertEquals("authType=$authType", expected, capabilityFor(link(authType = authType)))
        }
        // The meaningful values the vendor actually emits (`cke.java:38-43`).
        assertEquals(SecretAuthCapability.HUAWEI_HICHAIN, capabilityFor(link(authType = 1)))
        assertEquals(SecretAuthCapability.HUAWEI_HICHAIN_LITE, capabilityFor(link(authType = 2)))
        assertEquals(SecretAuthCapability.HUAWEI_HICHAIN, capabilityFor(link(authType = 3)))
        assertEquals(SecretAuthCapability.HUAWEI_HICHAIN3, capabilityFor(link(authType = 4)))
        assertNull(capabilityFor(link(authType = 0)))
        assertNull(capabilityFor(link(authType = 5)))
        assertEquals(SecretAuthCapability.HUAWEI_HICHAIN_LITE, capabilityFor(link(authType = 8)))
        assertNull(capabilityFor(link(authType = 9)))
    }

    // --- request mapping ---------------------------------------------------------------------

    @Test
    fun `huaweiAuthRequest copies the link, credentials and pairing requester`() {
        val credentials = CredentialReader { key -> key.toByteArray() }
        val writer = object : CredentialWriter {
            override suspend fun put(key: String, value: ByteArray) = Unit
            override suspend fun remove(key: String) = Unit
        }
        val pairingCodes = NoPairingCodes
        val context = SessionContext("AA:BB:CC:DD:EE:FF", credentials, writer)
        val link = link(
            authType = 4,
            randA = RAND_A,
            authVersion = 0x0300,
            bondStatus = 1,
            encryptionMethod = 1,
            authKeyInfoFlag = 0,
        )

        val request = huaweiAuthRequest(link, context, pairingCodes)

        assertEquals("AA:BB:CC:DD:EE:FF", request.address)
        assertNull("SessionContext has no display name yet (TODO HW-03)", request.deviceName)
        assertEquals(0x0300, request.authVersion)
        assertEquals(4, request.authType)
        assertEquals(1, request.bondStatus)
        assertArrayEquals(RAND_A, request.randA)
        assertEquals(1, request.encryptionMethod)
        assertEquals(0, request.authKeyInfoFlag)
        assertSame(credentials, request.credentials)
        assertSame(writer, request.credentialWriter)
        assertSame(pairingCodes, request.pairingCodes)
    }

    @Test
    fun `huaweiAuthRequest keeps absent optional link fields null`() {
        val request = huaweiAuthRequest(link(authType = 2, bondStatus = null, authKeyInfoFlag = null), context(), NoPairingCodes)
        assertNull(request.bondStatus)
        assertNull(request.authKeyInfoFlag)
    }

    @Test
    fun `huaweiAuthRequest refuses a link without RandA`() {
        val error = assertThrows(WearableProtocolException::class.java) {
            huaweiAuthRequest(link(authType = 4, randA = null), context(), NoPairingCodes)
        }
        assertEquals("Huawei link parameters are missing RandA (TLV 5)", error.message)
    }

    // --- transport channel adapter -----------------------------------------------------------

    @Test
    fun `transport channel sends the decoded TLVs clear text and returns response TLVs`() = runTest {
        val requests = mutableListOf<HuaweiCommand>()
        val transport = object : HuaweiCommandChannel {
            override suspend fun request(command: HuaweiCommand, encrypted: Boolean): HuaweiCommand {
                requests += command
                assertEquals("auth commands are clear text", false, encrypted)
                return HuaweiCommand(0x01, 0x13, listOf(Tlv.u8(HuaweiCommand.ERROR_TAG, 0)))
            }
        }
        val payload = TlvCodec.encode(listOf(Tlv.u8(1, 1), Tlv(2, "cafe".hexToBytes())))

        val reply = TransportHuaweiChannel(transport).exchange(0x01, 0x13, payload, timeoutMs = 1_000)

        val sent = requests.single()
        assertEquals(0x01, sent.serviceId)
        assertEquals(0x13, sent.commandId)
        assertArrayEquals(payload, TlvCodec.encode(sent.tlvs))
        // The reply's service/command prefix is dropped; only the TLV list crosses the API.
        assertArrayEquals(TlvCodec.encode(listOf(Tlv.u8(HuaweiCommand.ERROR_TAG, 0))), reply)
    }

    @Test
    fun `transport channel rejects a malformed TLV payload before writing`() {
        val transport = object : HuaweiCommandChannel {
            override suspend fun request(command: HuaweiCommand, encrypted: Boolean): HuaweiCommand = command
        }
        // Tag 1 claims a 2-byte value but only one byte follows.
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                TransportHuaweiChannel(transport).exchange(1, 1, byteArrayOf(1, 2, 9), timeoutMs = 1_000)
            }
        }
    }

    @Test(expected = TimeoutCancellationException::class)
    fun `transport channel bounds the exchange with the sealed timeout`() = runTest {
        val transport = object : HuaweiCommandChannel {
            override suspend fun request(command: HuaweiCommand, encrypted: Boolean): HuaweiCommand {
                delay(60_000)
                return command
            }
        }
        TransportHuaweiChannel(transport).exchange(1, 1, ByteArray(0), timeoutMs = 100)
    }

    // --- cipher mode mapping -----------------------------------------------------------------

    @Test
    fun `cipherModeOr maps the sealed mode and keeps the fallback when unset`() {
        assertEquals(
            CipherMode.AES_GCM,
            HuaweiAuthResult(ByteArray(16), SecretCipherMode.AES_GCM).cipherModeOr(CipherMode.AES_CBC_PKCS5),
        )
        assertEquals(
            CipherMode.AES_CBC_PKCS5,
            HuaweiAuthResult(ByteArray(16), SecretCipherMode.AES_CBC_PKCS5).cipherModeOr(CipherMode.AES_GCM),
        )
        assertEquals(CipherMode.AES_GCM, HuaweiAuthResult(ByteArray(16)).cipherModeOr(CipherMode.AES_GCM))
        assertEquals(CipherMode.AES_CBC_PKCS5, HuaweiAuthResult(ByteArray(16)).cipherModeOr(CipherMode.AES_CBC_PKCS5))
    }

    // --- selection ---------------------------------------------------------------------------

    @Test
    fun `select ignores implementations without the capability and picks the highest priority`() {
        val capableLow = FakeSecretAuth("capable-low", priority = 80)
        val capableHigh = FakeSecretAuth("capable-high", priority = 200)
        val incapable = FakeSecretAuth("incapable", priority = 1_000, capabilities = emptySet())

        val selected = setOf(capableLow, incapable, capableHigh).select(WearableVendor.HUAWEI, SecretAuthCapability.HUAWEI_HICHAIN3)
        assertEquals("capable-high", selected?.implementationId)

        assertNull(setOf(capableLow, incapable).select(WearableVendor.XIAOMI, SecretAuthCapability.HUAWEI_HICHAIN3))
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun context(): SessionContext = SessionContext("AA:BB:CC:DD:EE:FF", credentials = { null })

    private fun link(
        authType: Int,
        randA: ByteArray? = RAND_A,
        authVersion: Int = 0x0300,
        bondStatus: Int? = null,
        encryptionMethod: Int = 0,
        authKeyInfoFlag: Int? = null,
    ): LinkParameters = LinkParameters(
        maxFrameSize = 64,
        singleFrameSize = 244,
        intervalMs = 10,
        authVersion = authVersion,
        randA = randA,
        authType = authType,
        authKeyInfoFlag = authKeyInfoFlag,
        bondStatus = bondStatus,
        encryptionMethod = encryptionMethod,
        singleFrameSizeDevice = null,
        raw = emptyList(),
    )

    private class FakeSecretAuth(
        override val implementationId: String,
        override val priority: Int = 100,
        override val capabilities: Set<SecretAuthCapability> = setOf(SecretAuthCapability.HUAWEI_HICHAIN3),
        override val vendors: Set<WearableVendor> = setOf(WearableVendor.HUAWEI),
    ) : SecretAuth

    private object NoPairingCodes : PairingCodeRequester {
        override suspend fun requestCode(request: PairingCodeRequest): String? = null
    }

    private companion object {
        val RAND_A: ByteArray = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf".hexToBytes()
    }
}
