package dev.zlt.companion.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Vectors mirror tests/test_client_sms.py and test_client_ussd.py. */
class ZltCodecTest {

    @Test fun `decodes a UCS2 body`() = assertEquals("Hi", ZltCodec.decodeSms("00480069"))

    @Test fun `decodes a real device sample`() =
        assertEquals("Activation", ZltCodec.decodeSms("00410063007400690076006100740069006F006E"))

    @Test fun `strips NUL padding`() = assertEquals("Hi", ZltCodec.decodeSms("004800690000"))

    @Test fun `non-hex bodies pass through`() = assertEquals("Plain text", ZltCodec.decodeSms("Plain text"))

    @Test fun `encodes as uppercase UCS2 hex`() = assertEquals("00480069", ZltCodec.encodeSms("Hi"))

    @Test fun `encode round-trips`() {
        listOf("Hello", "café ☕", "multi\nline", "").forEach {
            assertEquals(it, ZltCodec.decodeSms(ZltCodec.encodeSms(it)))
        }
    }

    @Test fun `plain text is GSM7`() = assertEquals("GSM7_default", ZltCodec.smsEncodeType("Hello 123"))

    @Test fun `e acute is still GSM7`() = assertEquals("GSM7_default", ZltCodec.smsEncodeType("café"))

    @Test fun `foreign characters force UNICODE`() = assertEquals("UNICODE", ZltCodec.smsEncodeType("café ☕"))

    @Test fun `part counts follow the encoding`() {
        assertEquals(0 to 160, ZltCodec.smsParts(""))
        assertEquals(1 to 160, ZltCodec.smsParts("a".repeat(160)))
        assertEquals(2 to 153, ZltCodec.smsParts("a".repeat(161)))
        assertEquals(1 to 70, ZltCodec.smsParts("☕".repeat(70)))
        assertEquals(2 to 67, ZltCodec.smsParts("☕".repeat(71)))
    }

    @Test fun `sms time matches the device format`() {
        val at = ZonedDateTime.of(2026, 7, 24, 15, 28, 20, 0, ZoneOffset.ofHours(1))
        assertEquals("26;07;24;15;28;20;+1", ZltCodec.smsTime(at))
    }

    @Test fun `sms time with a negative offset`() {
        val at = ZonedDateTime.of(2026, 1, 2, 3, 4, 5, 0, ZoneOffset.ofHours(-5))
        assertEquals("26;01;02;03;04;05;-5", ZltCodec.smsTime(at))
    }

    @Test fun `parses both date separators`() {
        assertEquals("2026-07-24 15:28", ZltCodec.parseSmsDate("26,07,24,15,28,20,+4"))
        assertEquals("2026-07-24 15:28", ZltCodec.parseSmsDate("26;07;24;15;28;20;+4"))
        assertEquals("whenever", ZltCodec.parseSmsDate("whenever"))
    }

    @Test fun `msg id list has a trailing separator`() =
        assertEquals("659;658;", ZltCodec.msgIdList(listOf("659", "658")))

    @Test fun `msg id list refuses ids that would widen a delete`() {
        assertThrows(SmsFailed::class.java) { ZltCodec.msgIdList(listOf("1;2")) }
        assertThrows(SmsFailed::class.java) { ZltCodec.msgIdList(listOf("1 2")) }
        assertThrows(SmsFailed::class.java) { ZltCodec.msgIdList(emptyList()) }
        assertThrows(SmsFailed::class.java) { ZltCodec.msgIdList(listOf(" ")) }
    }

    @Test fun `USSD UCS2 by data coding scheme`() = assertEquals("Hi", ZltCodec.decodeUssd("00480069", "72"))

    @Test fun `USSD single-byte scheme`() = assertEquals("Hi", ZltCodec.decodeUssd("4869", "15"))

    @Test fun `USSD non-hex passes through`() = assertEquals("Balance: 5", ZltCodec.decodeUssd("Balance: 5", "72"))

    @Test fun `gsm7 check`() {
        assertTrue(ZltCodec.isGsm7("Hello {}€"))
        assertFalse(ZltCodec.isGsm7("你好"))
    }
}
