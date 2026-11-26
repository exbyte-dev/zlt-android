package dev.zlt.companion.net

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * SMS and USSD, ported from `ZltClient.sms_*` and `ZltClient.ussd_*` in
 * zlt/client.py. They sit on [ZltClient]'s public reads and writes rather than
 * inside it, so the session and lockout logic stays in one place.
 *
 * Timeouts are expressed as a number of polls rather than a wall-clock
 * deadline. That keeps them deterministic under a test dispatcher, where
 * [delay] is virtual and a real clock would never move.
 */

data class SmsMessage(
    val id: String,
    val number: String,
    val text: String,
    /** `YYYY-MM-DD HH:MM`, or the device's raw string if it would not parse. */
    val date: String,
    val unread: Boolean,
    val outgoing: Boolean,
)

enum class UssdState { COMPLETE, PROMPT, ERROR, TIMEOUT }

data class UssdResult(val text: String, val state: UssdState)

/** Timing for the SMS and USSD poll loops; tests shrink these to nothing. */
data class PollTiming(
    val settleMs: Long,
    val intervalMs: Long,
    val timeoutMs: Long,
) {
    val attempts: Int get() = (timeoutMs / intervalMs.coerceAtLeast(1)).toInt().coerceAtLeast(1)

    companion object {
        val SMS = PollTiming(
            ZltProtocol.SMS_SETTLE_MS,
            ZltProtocol.SMS_POLL_INTERVAL_MS,
            ZltProtocol.SMS_TIMEOUT_MS,
        )
        val USSD = PollTiming(0, ZltProtocol.USSD_POLL_INTERVAL_MS, ZltProtocol.USSD_TIMEOUT_MS)
    }
}

// --- SMS --------------------------------------------------------------------

/** The inbox, newest first. */
suspend fun ZltClient.smsList(limit: Int = ZltProtocol.SMS_LIMIT): List<SmsMessage> {
    ensureSession()
    val data = getObject(ZltProtocol.SMS_LIST_CMD, extra = ZltProtocol.SMS_LIST_PARAMS)
    // A device that speaks a different SMS API should say so, not hand back a
    // silently empty inbox.
    val rows = data["messages"] as? JsonArray
        ?: throw SmsFailed("The router did not answer with a message list. It may use a different SMS API.")
    // data_per_page is advisory, so the cap is applied here as well.
    return rows.take(limit).mapNotNull { (it as? JsonObject)?.toSms() }
}

private fun JsonObject.field(name: String): String = (this[name] as? JsonPrimitive)?.content.orEmpty()

private fun JsonObject.toSms(): SmsMessage {
    val tag = field("tag").trim()
    return SmsMessage(
        id = field("id"),
        number = field("number"),
        text = ZltCodec.decodeSms(field("content")),
        date = ZltCodec.parseSmsDate(field("date")),
        unread = tag == ZltProtocol.SMS_TAG_UNREAD,
        outgoing = tag in ZltProtocol.SMS_TAGS_OUTGOING,
    )
}

/** Sends one message and waits for the network to confirm it. Costs money. */
suspend fun ZltClient.smsSend(number: String, text: String, timing: PollTiming = PollTiming.SMS) {
    val cleanNumber = number.trim()
    val cleanText = text.trim()
    if (cleanNumber.isEmpty()) throw SmsFailed("Enter a number to send to.")
    if (cleanText.isEmpty()) throw SmsFailed("The message is empty.")
    val data = post(
        ZltProtocol.GOFORM_SEND_SMS,
        linkedMapOf(
            "Number" to cleanNumber,
            "sms_time" to ZltCodec.smsTime(),
            "MessageBody" to ZltCodec.encodeSms(cleanText),
            "ID" to ZltProtocol.SMS_NEW_ID,
            "encode_type" to ZltCodec.smsEncodeType(cleanText),
        ),
    )
    if (data["result"] != ZltProtocol.RESULT_SUCCESS) {
        throw SmsFailed("The router would not send the message (it answered \"${data["result"].orEmpty()}\").")
    }
    smsPoll(timing, ZltProtocol.SMS_SEND_SLOT, failure = "The network rejected the message.",
        timeout = "Timed out waiting for the network to confirm the message.")
}

/** Marks messages read. There is no way back to unread on this device. */
suspend fun ZltClient.smsMarkRead(ids: Collection<String>): Int {
    val msgId = ZltCodec.msgIdList(ids)
    val data = post(
        ZltProtocol.GOFORM_SMS_READ,
        linkedMapOf("msg_id" to msgId, "tag" to ZltProtocol.SMS_READ_TAG),
    )
    if (data["result"] != ZltProtocol.RESULT_SUCCESS) {
        throw SmsFailed("The router would not mark the messages read (it answered \"${data["result"].orEmpty()}\").")
    }
    return ids.size
}

/** Deletes messages and waits for the device to confirm. Permanent. */
suspend fun ZltClient.smsDelete(ids: Collection<String>, timing: PollTiming = PollTiming.SMS): Int {
    val msgId = ZltCodec.msgIdList(ids)
    val data = post(ZltProtocol.GOFORM_SMS_DELETE, linkedMapOf("msg_id" to msgId))
    if (data["result"] != ZltProtocol.RESULT_SUCCESS) {
        throw SmsFailed("The router would not delete the messages (it answered \"${data["result"].orEmpty()}\").")
    }
    smsPoll(timing, ZltProtocol.SMS_DELETE_SLOT, failure = "The router could not delete the messages.",
        timeout = "Timed out waiting for the router to confirm the delete.")
    return ids.size
}

/**
 * Send and delete report on the same field with the same codes, differing
 * only in the slot, so they share one poll. A missing status means nothing has
 * landed on the slot yet and is treated as pending, not as failure.
 */
private suspend fun ZltClient.smsPoll(timing: PollTiming, slot: String, failure: String, timeout: String) {
    if (timing.settleMs > 0) delay(timing.settleMs)
    repeat(timing.attempts) { attempt ->
        val data = get(ZltProtocol.SMS_STATUS_CMD, extra = mapOf("sms_cmd" to slot))
        when (data[ZltProtocol.SMS_STATUS_FIELD].orEmpty().trim()) {
            ZltProtocol.SMS_STATUS_DONE -> return
            ZltProtocol.SMS_STATUS_FAILED -> throw SmsFailed(failure)
        }
        if (attempt < timing.attempts - 1) delay(timing.intervalMs)
    }
    throw SmsFailed(timeout)
}

// --- USSD -------------------------------------------------------------------

suspend fun ZltClient.ussdSend(code: String, timing: PollTiming = PollTiming.USSD): UssdResult {
    post(
        ZltProtocol.GOFORM_USSD,
        linkedMapOf(
            ZltProtocol.USSD_OPERATOR_FIELD to ZltProtocol.USSD_OP_SEND,
            ZltProtocol.USSD_SEND_FIELD to code,
        ),
    )
    return ussdPoll(timing)
}

suspend fun ZltClient.ussdReply(text: String, timing: PollTiming = PollTiming.USSD): UssdResult {
    post(
        ZltProtocol.GOFORM_USSD,
        linkedMapOf(
            ZltProtocol.USSD_OPERATOR_FIELD to ZltProtocol.USSD_OP_REPLY,
            ZltProtocol.USSD_REPLY_FIELD to text,
        ),
    )
    return ussdPoll(timing)
}

suspend fun ZltClient.ussdCancel() {
    post(ZltProtocol.GOFORM_USSD, linkedMapOf(ZltProtocol.USSD_OPERATOR_FIELD to ZltProtocol.USSD_OP_CANCEL))
}

private suspend fun ZltClient.ussdPoll(timing: PollTiming): UssdResult {
    repeat(timing.attempts) { attempt ->
        val raw = get(ZltProtocol.USSD_FLAG_KEY)
        // Absent entirely means a different USSD API. Failing fast beats
        // polling silently until the timeout.
        val flag = raw[ZltProtocol.USSD_FLAG_KEY]?.trim()
            ?: throw UssdFailed("The router answered without a USSD status. It may use a different USSD API.")
        when {
            flag == ZltProtocol.USSD_FLAG_RECEIVED -> return readUssdData()
            flag in ZltProtocol.USSD_FLAG_TIMEOUT -> return UssdResult("", UssdState.TIMEOUT)
            flag in ZltProtocol.USSD_FLAG_ERRORS ->
                return UssdResult(ZltProtocol.USSD_FLAG_ERRORS.getValue(flag), UssdState.ERROR)
        }
        if (attempt < timing.attempts - 1) delay(timing.intervalMs)
    }
    return UssdResult("", UssdState.TIMEOUT)
}

private suspend fun ZltClient.readUssdData(): UssdResult {
    val data = get(ZltProtocol.USSD_DATA_CMD)
    val text = ZltCodec.decodeUssd(
        data[ZltProtocol.USSD_DATA_FIELD].orEmpty(),
        data[ZltProtocol.USSD_DCS_FIELD].orEmpty(),
    )
    val prompt = data[ZltProtocol.USSD_ACTION_FIELD].orEmpty().trim() == ZltProtocol.USSD_ACTION_PROMPT
    return UssdResult(text, if (prompt) UssdState.PROMPT else UssdState.COMPLETE)
}
