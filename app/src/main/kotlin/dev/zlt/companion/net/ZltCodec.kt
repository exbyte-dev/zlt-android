package dev.zlt.companion.net

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * The text encodings the device uses for SMS and USSD, ported from the
 * `_decode_*` / `_encode_sms` / `_sms_*` helpers in zlt/client.py.
 *
 * Pure functions, so ZltCodecTest can pin them without a router.
 */
internal object ZltCodec {

    /**
     * GSM 03.38 basic set, lifted verbatim (via the Python) from the device's
     * own GSM7_Table. A message made only of these goes out as GSM7, 160
     * characters per part; anything else is UNICODE at 70 per part.
     */
    private val GSM7_CHARS: Set<Char> = (
        "\n\u000c\r !\"#$%&'()*+,-./0123456789:;<=>?@" +
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_" +
            "abcdefghijklmnopqrstuvwxyz{|}~" +
            " ¡£¤¥§¿ÄÅÆÇÉÑÖØÜßàäåæèéìñòöøùüΓΔΘΛΞΠΣΦΨΩ€"
        ).toSet()

    const val ENCODE_GSM7 = "GSM7_default"
    const val ENCODE_UNICODE = "UNICODE"

    /** Parses a device hex payload, or null if it is not hex at all. */
    fun hexBytes(data: String): ByteArray? {
        if (data.length % 2 != 0) return null
        val out = ByteArray(data.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(data[i * 2], 16)
            val lo = Character.digit(data[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /**
     * Decodes `ussd_data` using its data-coding scheme. UCS2 (`(dcs & 0x0C) ==
     * 0x08`, e.g. 72) is UTF-16BE; anything else is one byte per character.
     * Plain text from firmware that does not hex-encode is returned unchanged.
     */
    fun decodeUssd(data: String, dcs: String): String {
        if (data.isEmpty()) return ""
        val raw = hexBytes(data) ?: return data
        val dcsValue = dcs.trim().toIntOrNull() ?: 0
        return if ((dcsValue and ZltProtocol.USSD_DCS_UCS2_MASK) == ZltProtocol.USSD_DCS_UCS2_VALUE) {
            String(raw, Charsets.UTF_16BE)
        } else {
            String(raw, Charsets.ISO_8859_1)
        }
    }

    /** SMS bodies carry no DCS: always UCS2 hex, with NUL padding dropped. */
    fun decodeSms(content: String): String {
        if (content.isEmpty()) return ""
        val raw = hexBytes(content) ?: return content
        if (raw.size % 2 != 0) return content
        return String(raw, Charsets.UTF_16BE).replace("\u0000", "")
    }

    /** `MessageBody` is UCS2 hex, uppercase, whatever the encode type. */
    fun encodeSms(text: String): String =
        text.toByteArray(Charsets.UTF_16BE).joinToString("") { "%02X".format(it) }

    fun isGsm7(text: String): Boolean = text.all { it in GSM7_CHARS }

    fun smsEncodeType(text: String): String = if (isGsm7(text)) ENCODE_GSM7 else ENCODE_UNICODE

    /**
     * How many SMS parts a body will cost, and how many characters each holds.
     * Single parts hold 160/70; concatenated parts lose room to the header and
     * hold 153/67. Shown under the compose field, because the web dashboard's
     * users were surprised by the cost of one foreign character.
     */
    fun smsParts(text: String): Pair<Int, Int> {
        val gsm = isGsm7(text)
        val single = if (gsm) 160 else 70
        val multi = if (gsm) 153 else 67
        val length = text.length
        return when {
            length == 0 -> 0 to single
            length <= single -> 1 to single
            else -> ((length + multi - 1) / multi) to multi
        }
    }

    /**
     * `sms_time` as the device's getCurrentTimeString() writes it:
     * `YY;MM;DD;HH;MM;SS;<signed whole-hour UTC offset>`.
     */
    fun smsTime(now: ZonedDateTime = ZonedDateTime.now()): String {
        val hours = now.offset.totalSeconds / 3600
        val sign = if (hours >= 0) "+" else ""
        return now.format(SMS_TIME_FORMAT) + ";$sign$hours"
    }

    private val SMS_TIME_FORMAT = DateTimeFormatter.ofPattern("yy;MM;dd;HH;mm;ss")

    /**
     * The inbox timestamp, comma- or semicolon-separated, as
     * `YYYY-MM-DD HH:MM`. Anything that does not fit is handed back untouched.
     */
    fun parseSmsDate(raw: String): String {
        val parts = raw.trim().split(';', ',')
        if (parts.size < 6) return raw
        val numbers = parts.take(5).map { it.trim().toIntOrNull() ?: return raw }
        val (yy, mm, dd, hh) = numbers
        val mi = numbers[4]
        return "20%02d-%02d-%02d %02d:%02d".format(yy, mm, dd, hh, mi)
    }

    /**
     * The `msg_id` SET_MSG_READ and DELETE_SMS expect: `659;658;`, trailing
     * separator included. An id carrying a `;` would widen a permanent delete
     * to messages nobody picked, so it is refused rather than sanitised.
     */
    fun msgIdList(ids: Collection<String>): String {
        val clean = ids.map { it.trim() }
        if (clean.isEmpty() || clean.any { it.isEmpty() }) throw SmsFailed("No messages were selected.")
        clean.forEach { id ->
            if (';' in id || id.any { it.isWhitespace() }) throw SmsFailed("Invalid message id \"$id\".")
        }
        return clean.joinToString(";") + ";"
    }
}
