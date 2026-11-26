package dev.zlt.companion.net

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.URLDecoder

/**
 * A stand-in router, served entirely in-process.
 *
 * This exists so the app can be seen working without the hardware — by anyone
 * evaluating it, and by whoever reviews it for the Play Store, who will not
 * have a ZLT T10D MAX on their desk.
 *
 * It plugs into the `baseClient` parameter [ZltClient] already takes, so it
 * answers at the HTTP layer and nothing above it changes: the login handshake,
 * the flat-JSON parsing, [dev.zlt.companion.data.RouterRepository] and the
 * whole UI run exactly as they do against a real device. A fake further up
 * would skip the protocol layer and drift from it.
 *
 * State is per-instance, so one demo session cannot leak into the next.
 */
class DemoTransport : Interceptor {

    /** proc_get key -> value. Mutable so a mode change visibly takes effect. */
    private val values: MutableMap<String, String> = linkedMapOf(
        "network_type" to "LTE",
        "rssi" to "-58",
        "signalbar" to "4",
        "lte_rsrq" to "-9",
        "lte_pci" to "204",
        // Spelled out rather than imported from ConnectionState, following the
        // convention RouterMock states: these are wire values, and a renamed
        // constant should break a test rather than move both sides at once.
        "ppp_status" to "ppp_connected",
        "lte_rsrp" to "-78",
        "lte_band" to "3",
        "lte_snr" to "14",
        "net_select" to NetworkMode.LTE_ONLY.value,
        "current_network_mode" to "LTE",
        // Empty on this hardware, as on the real device. Present so the
        // repository's "did the device drop the mode keys?" check sees them.
        "net_select_mode" to "",
        "m_netselect_save" to "",
    )

    /**
     * Whether the demo session has logged in. Held here rather than in a cookie
     * so the login handshake is still exercised without cookie plumbing.
     */
    private var loggedIn = false

    /** How many status reads have been served; drives the gentle jitter. */
    private var statusReads = 0

    /** The demo inbox, newest first, in the device's own row shape. */
    private val inbox: MutableList<DemoSms> = mutableListOf(
        DemoSms("12", "Bank", "Your OTP is 482913. It expires in 10 minutes.", "26,11,26,09,41,10,+1", "1"),
        DemoSms("11", "+2348012345678", "Running 10 mins late, see you at the gate.", "26,11,25,18,02,44,+1", "1"),
        DemoSms("10", "131", "Your data plan renews tomorrow. Dial *131# to manage it.", "26,11,24,12,15,03,+1", "0"),
        DemoSms("9", "+2348098765432", "Thanks! Got it.", "26,11,22,20,30,51,+1", "2"),
    )
    private var nextSmsId = 13

    /** USSD session: what the next ussd_data_info read answers. */
    private var ussdText = ""
    private var ussdPrompt = false
    private var ussdFlag = "0"

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = if (request.method == "POST") handlePost(request) else handleGet(request.url)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody(JSON))
            .build()
    }

    private fun handleGet(url: HttpUrl): String {
        // OkHttp decodes %2C back to a comma for us.
        val cmds = url.queryParameter("cmd").orEmpty().split(',').filter { it.isNotEmpty() }
        return when {
            "get_token" in cmds -> json("token" to if (loggedIn) DEMO_TOKEN else "")
            "get_random_login" in cmds -> json("random_login" to DEMO_NONCE)
            "psw_fail_num_str" in cmds -> json(
                "psw_fail_num_str" to ZltProtocol.MAX_LOGIN_COUNT.toString(),
                "login_lock_time" to ZltProtocol.DEFAULT_LOCK_TIME.toString(),
            )
            ZltProtocol.SMS_LIST_CMD in cmds -> inboxJson()
            // Every send and delete lands immediately in demo mode.
            ZltProtocol.SMS_STATUS_CMD in cmds -> json(ZltProtocol.SMS_STATUS_FIELD to ZltProtocol.SMS_STATUS_DONE)
            ZltProtocol.USSD_FLAG_KEY in cmds -> json(ZltProtocol.USSD_FLAG_KEY to ussdFlag)
            ZltProtocol.USSD_DATA_CMD in cmds -> json(
                ZltProtocol.USSD_DATA_FIELD to ZltCodec.encodeSms(ussdText),
                ZltProtocol.USSD_ACTION_FIELD to if (ussdPrompt) ZltProtocol.USSD_ACTION_PROMPT else "0",
                ZltProtocol.USSD_DCS_FIELD to "72",
            )
            // Authed keys read back empty until logged in, exactly as the
            // device does it, so the repository's fallback path stays real.
            else -> {
                if ("rssi" in cmds) statusReads++
                json(*cmds.map { it to visibleValue(it) }.toTypedArray())
            }
        }
    }

    private fun visibleValue(key: String): String = when {
        key in ZltProtocol.AUTHED_KEYS && !loggedIn -> ""
        key in JITTERED -> jittered(values[key].orEmpty())
        else -> values[key].orEmpty()
    }

    /**
     * Small wobble around the fixture, so the walk-test graph has something
     * to draw. The first read is the fixture exactly, and every offset keeps
     * the reading in the same quality tier.
     */
    private fun jittered(raw: String): String {
        val base = raw.toIntOrNull() ?: return raw
        val offset = JITTER[(statusReads - 1).coerceAtLeast(0) % JITTER.size]
        return (base + offset).toString()
    }

    private fun inboxJson(): String {
        if (!loggedIn) return "{\"messages\":[]}"
        return inbox.joinToString(",", "{\"messages\":[", "]}") { sms ->
            json(
                "id" to sms.id,
                "number" to sms.number,
                "content" to ZltCodec.encodeSms(sms.text),
                "tag" to sms.tag,
                "date" to sms.date,
                "draft_group_id" to "",
            )
        }
    }

    private fun ids(fields: Map<String, String>): Set<String> =
        fields["msg_id"].orEmpty().split(';').filter { it.isNotEmpty() }.toSet()

    private fun ussd(fields: Map<String, String>) {
        when (fields[ZltProtocol.USSD_OPERATOR_FIELD]) {
            ZltProtocol.USSD_OP_SEND -> {
                val code = fields[ZltProtocol.USSD_SEND_FIELD].orEmpty().trim()
                if (code.startsWith("*310")) {
                    ussdText = "Your balance is 1,250.00. Data: 3.2GB, valid until 30/11/2026."
                    ussdPrompt = false
                } else {
                    ussdText = "Demo menu\n1. Check data balance\n2. Buy data\n3. Exit"
                    ussdPrompt = true
                }
                ussdFlag = ZltProtocol.USSD_FLAG_RECEIVED
            }
            ZltProtocol.USSD_OP_REPLY -> {
                when (fields[ZltProtocol.USSD_REPLY_FIELD].orEmpty().trim()) {
                    "1" -> { ussdText = "You have 3.2GB left, valid until 30/11/2026."; ussdPrompt = false }
                    "2" -> { ussdText = "Buy data\n1. 1GB for 7 days\n2. 5GB for 30 days\n0. Back"; ussdPrompt = true }
                    else -> { ussdText = "Thank you. Goodbye."; ussdPrompt = false }
                }
                ussdFlag = ZltProtocol.USSD_FLAG_RECEIVED
            }
            else -> {
                ussdText = ""
                ussdPrompt = false
                ussdFlag = "0"
            }
        }
    }

    private fun handlePost(request: Request): String {
        val fields = formFields(request)
        return when (fields["goformId"]) {
            ZltProtocol.GOFORM_LOGIN -> {
                loggedIn = true
                json("result" to "0")
            }
            ZltProtocol.GOFORM_SET_BEARER -> {
                val requested = fields["BearerPreference"].orEmpty()
                if (NetworkMode.fromValue(requested) == null) {
                    json("result" to "failure")
                } else {
                    values["net_select"] = requested
                    json("result" to ZltProtocol.RESULT_SUCCESS)
                }
            }
            ZltProtocol.GOFORM_SEND_SMS -> {
                val body = ZltCodec.decodeSms(fields["MessageBody"].orEmpty())
                inbox.add(
                    0,
                    DemoSms((nextSmsId++).toString(), fields["Number"].orEmpty(), body,
                        fields["sms_time"].orEmpty(), "2"),
                )
                json("result" to ZltProtocol.RESULT_SUCCESS)
            }
            ZltProtocol.GOFORM_SMS_READ -> {
                val ids = ids(fields)
                inbox.replaceAll { if (it.id in ids && it.tag == "1") it.copy(tag = "0") else it }
                json("result" to ZltProtocol.RESULT_SUCCESS)
            }
            ZltProtocol.GOFORM_SMS_DELETE -> {
                val ids = ids(fields)
                inbox.removeAll { it.id in ids }
                json("result" to ZltProtocol.RESULT_SUCCESS)
            }
            ZltProtocol.GOFORM_USSD -> {
                ussd(fields)
                json("result" to ZltProtocol.RESULT_SUCCESS)
            }
            else -> json("result" to ZltProtocol.RESULT_SUCCESS)
        }
    }

    private fun formFields(request: Request): Map<String, String> {
        val buffer = okio.Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
            .split('&')
            .filter { it.isNotEmpty() }
            .associate { pair ->
                val name = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                decode(name) to decode(value)
            }
    }

    private fun decode(value: String): String = URLDecoder.decode(value, "UTF-8")

    /** The device answers a flat object of string values; so does this. */
    private fun json(vararg pairs: Pair<String, String>): String =
        pairs.joinToString(prefix = "{", postfix = "}") { (key, value) ->
            "\"${escape(key)}\":\"${escape(value)}\""
        }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    private data class DemoSms(
        val id: String,
        val number: String,
        val text: String,
        val date: String,
        val tag: String,
    )

    companion object {
        private val JITTERED = setOf("lte_rsrp", "rssi")
        private val JITTER = intArrayOf(0, -1, 1, -2, 0, 2, 1, -1, 0, -2)

        private val JSON = "application/json".toMediaType()
        private const val DEMO_TOKEN = "demo-csrf-token"
        private const val DEMO_NONCE = "demo-nonce"

        /**
         * Demo mode never reaches the network, but [ZltClient] still builds URLs
         * from these, so the host has to pass [HostValidation].
         */
        val CREDENTIALS = RouterCredentials(
            host = "192.168.0.1",
            username = "admin",
            password = "demo",
        )

        /** A client whose every request is answered in-process. */
        fun okHttpClient(): OkHttpClient =
            OkHttpClient.Builder().addInterceptor(DemoTransport()).build()
    }
}
