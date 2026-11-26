package dev.zlt.companion.net

/**
 * Protocol constants, ported from zlt/client.py and docs/protocol.md.
 *
 * Everything device-specific lives here, matching how the Python project keeps
 * its constants in one block at the top of client.py: a firmware that differs
 * should need changes in this file and nowhere else.
 */
object ZltProtocol {

    const val PROC_GET = "reqproc/proc_get"
    const val PROC_POST = "reqproc/proc_post"

    /** Status keys the device answers without a session. */
    val OPEN_KEYS = listOf(
        "network_type", "rssi", "signalbar", "lte_rsrq", "lte_pci", "ppp_status",
    )

    /** Status keys that come back empty until logged in. */
    val AUTHED_KEYS = listOf("lte_rsrp", "lte_band", "lte_snr")

    /**
     * Keys queried to resolve the configured network mode. `net_select` is the
     * one actually populated on this hardware; the other two are kept as
     * fallbacks for other firmware builds, in the Python's resolution order.
     */
    val NET_KEYS = listOf(
        "current_network_mode", "net_select_mode", "m_netselect_save", "net_select",
    )

    const val GOFORM_LOGIN = "LOGIN"
    const val GOFORM_SET_BEARER = "SET_BEARER_PREFERENCE"

    /** Attempts remaining below this and the client refuses to try at all. */
    const val MIN_ATTEMPTS_TO_TRY = 2
    const val MAX_LOGIN_COUNT = 5
    const val DEFAULT_LOCK_TIME = 300

    /** LOGIN answers "0" on a fresh login and "4" when already logged in. */
    val LOGIN_SUCCESS_RESULTS = setOf("0", "4")

    /** Non-LOGIN writes answer with this instead. */
    const val RESULT_SUCCESS = "success"

    /**
     * Best-effort markers that a write was refused for want of a session. The
     * primary authentication check is always a non-empty `get_token`; this set
     * is only a backstop that triggers one re-login and retry.
     */
    val AUTH_FAIL_MARKERS = setOf("no_session", "session_error", "need_login", "not_login", "-1")

    // --- USSD ----------------------------------------------------------------
    // Ported from the USSD block at the top of zlt/client.py, which was captured
    // from the device's own js/service.js and confirmed against the live router.

    const val GOFORM_USSD = "USSD_PROCESS"
    const val USSD_OPERATOR_FIELD = "USSD_operator"
    const val USSD_SEND_FIELD = "USSD_send_number"
    const val USSD_REPLY_FIELD = "USSD_reply_number"
    const val USSD_OP_SEND = "ussd_send"
    const val USSD_OP_REPLY = "ussd_reply"
    const val USSD_OP_CANCEL = "ussd_cancel"

    /** Polled on its own while the network answers. */
    const val USSD_FLAG_KEY = "ussd_write_flag"

    /** Aggregate cmd; must be requested alone. */
    const val USSD_DATA_CMD = "ussd_data_info"
    const val USSD_DATA_FIELD = "ussd_data"
    const val USSD_ACTION_FIELD = "ussd_action"
    const val USSD_DCS_FIELD = "ussd_dcs"

    const val USSD_FLAG_RECEIVED = "16"
    val USSD_FLAG_TIMEOUT = setOf("3", "4", "unknown")
    val USSD_FLAG_ERRORS = mapOf(
        "1" to "no service",
        "2" to "network terminated",
        "10" to "retry",
        "41" to "operation not supported",
        "99" to "unsupported",
    )

    /** `ussd_action` "1" means the network is waiting for a reply. */
    const val USSD_ACTION_PROMPT = "1"
    const val USSD_DCS_UCS2_MASK = 0x0C
    const val USSD_DCS_UCS2_VALUE = 0x08
    const val USSD_TIMEOUT_MS = 20_000L
    const val USSD_POLL_INTERVAL_MS = 1_000L

    // --- SMS -----------------------------------------------------------------
    // Ported from the SMS block in zlt/client.py; see "SMS (live-verified)" in
    // docs/protocol.md.

    /** Aggregate cmd that takes its own query parameters alongside `cmd`. */
    const val SMS_LIST_CMD = "sms_data_total"
    const val SMS_STATUS_CMD = "sms_cmd_status_info"
    const val GOFORM_SEND_SMS = "SEND_SMS"
    const val GOFORM_SMS_READ = "SET_MSG_READ"
    const val GOFORM_SMS_DELETE = "DELETE_SMS"

    /** Advisory only: the device answers with as many rows as it likes. */
    val SMS_LIST_PARAMS = linkedMapOf(
        "page" to "0",
        "data_per_page" to "500",
        "mem_store" to "1",
        "tags" to "10",
        "order_by" to "order by id desc",
    )

    const val SMS_TAG_UNREAD = "1"
    val SMS_TAGS_OUTGOING = setOf("2", "3", "4")
    const val SMS_NEW_ID = "-1"
    const val SMS_READ_TAG = "0"

    /** Which `sms_cmd` status slot each operation reports on. */
    const val SMS_SEND_SLOT = "4"
    const val SMS_DELETE_SLOT = "6"
    const val SMS_STATUS_FIELD = "sms_cmd_status_result"
    const val SMS_STATUS_FAILED = "2"
    const val SMS_STATUS_DONE = "3"

    /** The stock UI waits this long before its first status poll. */
    const val SMS_SETTLE_MS = 1_000L
    const val SMS_TIMEOUT_MS = 30_000L
    const val SMS_POLL_INTERVAL_MS = 3_000L
    const val SMS_LIMIT = 200
}

/**
 * The five distinct BearerPreference values the device accepts. The Python maps
 * eight friendly aliases onto these; the app only needs the canonical five, each
 * with the label the stock web UI uses.
 *
 * Note that 3G is `TD_W`, not `Only_WCDMA` — this is called out explicitly in
 * the Python's protocol notes as a live-verified correction.
 */
enum class NetworkMode(val value: String, val label: String, val shortLabel: String) {
    AUTO("NETWORK_auto", "Automatic", "Auto"),
    LTE_ONLY("Only_LTE", "4G only", "4G"),
    LTE_3G("TD_W_LTE", "4G and 3G", "4G/3G"),
    WCDMA_ONLY("TD_W", "3G only", "3G"),
    GSM_ONLY("Only_GSM", "2G only", "2G");

    companion object {
        fun fromValue(value: String): NetworkMode? = entries.firstOrNull { it.value == value }
    }
}

/** Credentials for one router. */
data class RouterCredentials(
    val host: String,
    val username: String,
    val password: String,
) {
    /** The origin the Python's Config.host holds, e.g. `http://192.168.0.1`. */
    val baseUrl: String get() = "http://$host"
}

sealed class ZltException(message: String) : Exception(message)

/** Network failure, timeout, or a response that was not JSON at all. */
class RouterUnreachable(message: String) : ZltException(message)

/**
 * The platform blocked the request because the address is not in the app's
 * permitted-cleartext list. Distinct from [RouterUnreachable] because the fix is
 * completely different: nothing is wrong with the network.
 */
class CleartextBlocked(val host: String) : ZltException(
    "Android blocked the connection to $host because it is not in the app's " +
        "list of permitted local addresses.",
)

/** Login was rejected, or could not be attempted for want of a password. */
/** [rejected] is true when the router turned the password down, as opposed to never being asked. */
class LoginFailed(message: String, val rejected: Boolean = false) : ZltException(message)

/** Refusing to log in: too few attempts remain before the device locks out. */
class LockedOut(
    val attemptsRemaining: Int,
    val lockSeconds: Int,
) : ZltException(
    "Only $attemptsRemaining login attempt(s) remain before the router locks " +
        "out for $lockSeconds seconds, so no attempt was made.",
)

/** The router answered a write with something other than success. */
class RouterRejected(message: String) : ZltException(message)

/** An SMS could not be read, sent, marked or deleted. */
class SmsFailed(message: String) : ZltException(message)

/** The device answered a USSD poll in a shape this client does not speak. */
class UssdFailed(message: String) : ZltException(message)
