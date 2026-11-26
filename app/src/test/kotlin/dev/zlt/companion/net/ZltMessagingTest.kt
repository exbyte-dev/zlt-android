package dev.zlt.companion.net

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** SMS and USSD against the mock router, mirroring the Python client tests. */
class ZltMessagingTest {

    private val router = RouterMock().apply { values["token"] = "1" }
    private val client = router.client()
    private val fast = PollTiming(settleMs = 0, intervalMs = 1, timeoutMs = 5)

    @After fun tearDown() = router.close()

    private fun inbox(vararg rows: String) {
        router.answer("sms_data_total", rows.joinToString(",", "{\"messages\":[", "]}"))
    }

    private fun row(id: String, tag: String, content: String = "00480069", number: String = "121") =
        """{"id":"$id","number":"$number","content":"$content","tag":"$tag","date":"26,07,24,15,28,20,+4","draft_group_id":""}"""

    private suspend inline fun <reified T : Throwable> assertFails(crossinline block: suspend () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("expected ${T::class.simpleName}")
        error("unreachable")
    }

    // --- SMS ----------------------------------------------------------------

    @Test fun `decodes an inbox row`() = runTest {
        inbox(row("7", "1"))
        assertEquals(
            listOf(SmsMessage("7", "121", "Hi", "2026-07-24 15:28", unread = true, outgoing = false)),
            client.smsList(),
        )
    }

    @Test fun `read and outgoing tags`() = runTest {
        inbox(row("2", "0"), row("1", "2"))
        val (read, sent) = client.smsList()
        assertFalse(read.unread)
        assertFalse(read.outgoing)
        assertTrue(sent.outgoing)
        assertFalse(sent.unread)
    }

    @Test fun `sends the captured inbox query`() = runTest {
        inbox()
        assertEquals(emptyList<SmsMessage>(), client.smsList())
        val url = router.requestsSeen.last().requestUrl!!
        assertEquals("sms_data_total", url.queryParameter("cmd"))
        assertEquals("1", url.queryParameter("mem_store"))
        assertEquals("10", url.queryParameter("tags"))
        assertEquals("order by id desc", url.queryParameter("order_by"))
        assertEquals("0", url.queryParameter("page"))
    }

    @Test fun `caps what the device returns`() = runTest {
        inbox(*(1..10).map { row(it.toString(), "0") }.toTypedArray())
        assertEquals(3, client.smsList(limit = 3).size)
    }

    @Test fun `a different SMS API fails loudly`() = runTest {
        router.answer("sms_data_total", "{\"result\":\"unsupported\"}")
        assertFails<SmsFailed> { client.smsList() }
    }

    @Test fun `send posts the captured body and waits out the idle slot`() = runTest {
        // The idle slot answers with no status key at all, as the live device does.
        router.answer("sms_cmd_status_info", "{\"messages\":[]}", status("1"), status("3"))
        client.smsSend("08012345678", "Hi", fast)
        val fields = router.postFields(0)
        assertEquals("SEND_SMS", fields["goformId"])
        assertEquals("08012345678", fields["Number"])
        assertEquals("00480069", fields["MessageBody"])
        assertEquals("-1", fields["ID"])
        assertEquals("GSM7_default", fields["encode_type"])
        assertTrue(fields.getValue("sms_time").matches(Regex("""\d\d;\d\d;\d\d;\d\d;\d\d;\d\d;[+-]?\d+""")))
        val slots = router.requestsSeen.mapNotNull { it.requestUrl?.queryParameter("sms_cmd") }
        assertEquals(listOf("4", "4", "4"), slots)
    }

    @Test fun `unicode bodies are marked`() = runTest {
        router.answer("sms_cmd_status_info", status("3"))
        client.smsSend("1", "café ☕", fast)
        assertEquals("UNICODE", router.postFields(0)["encode_type"])
    }

    @Test fun `network rejection raises`() = runTest {
        router.answer("sms_cmd_status_info", status("2"))
        assertFails<SmsFailed> { client.smsSend("1", "Hi", fast) }
    }

    @Test fun `router rejection of the post raises`() = runTest {
        router.queuePost("failure")
        assertFails<SmsFailed> { client.smsSend("1", "Hi", fast) }
    }

    @Test fun `send times out`() = runTest {
        assertFails<SmsFailed> { client.smsSend("1", "Hi", fast) }
    }

    @Test fun `empty recipient or body is refused before any post`() = runTest {
        assertFails<SmsFailed> { client.smsSend(" ", "Hi", fast) }
        assertFails<SmsFailed> { client.smsSend("1", " ", fast) }
        assertEquals(0, router.postCount())
    }

    @Test fun `mark read uses msg_id with trailing separator and tag 0`() = runTest {
        assertEquals(2, client.smsMarkRead(listOf("659", "658")))
        val fields = router.postFields(0)
        assertEquals("SET_MSG_READ", fields["goformId"])
        assertEquals("659;658;", fields["msg_id"])
        assertEquals("0", fields["tag"])
    }

    @Test fun `delete polls slot 6`() = runTest {
        router.answer("sms_cmd_status_info", status("3"))
        assertEquals(1, client.smsDelete(listOf("5"), fast))
        assertEquals("DELETE_SMS", router.postFields(0)["goformId"])
        assertEquals("5;", router.postFields(0)["msg_id"])
        assertEquals("6", router.requestsSeen.last().requestUrl!!.queryParameter("sms_cmd"))
    }

    // --- USSD ---------------------------------------------------------------

    private fun status(code: String) = "{\"sms_cmd_status_result\":\"$code\"}"

    private fun ussdReply(hex: String, action: String) {
        router.answer("ussd_data_info", """{"ussd_data":"$hex","ussd_action":"$action","ussd_dcs":"72"}""")
    }

    @Test fun `one-shot reply is complete`() = runTest {
        router.sequences["ussd_write_flag"] = ArrayDeque(listOf("15", "16"))
        ussdReply("00480069", "0")
        assertEquals(UssdResult("Hi", UssdState.COMPLETE), client.ussdSend("*310#", fast))
        val fields = router.postFields(0)
        assertEquals("USSD_PROCESS", fields["goformId"])
        assertEquals("ussd_send", fields["USSD_operator"])
        assertEquals("*310#", fields["USSD_send_number"])
    }

    @Test fun `menu reply is a prompt`() = runTest {
        router.values["ussd_write_flag"] = "16"
        ussdReply("00480069", "1")
        assertEquals(UssdState.PROMPT, client.ussdSend("*323#", fast).state)
    }

    @Test fun `reply posts the reply field`() = runTest {
        router.values["ussd_write_flag"] = "16"
        ussdReply("00480069", "0")
        client.ussdReply("1", fast)
        assertEquals("ussd_reply", router.postFields(0)["USSD_operator"])
        assertEquals("1", router.postFields(0)["USSD_reply_number"])
    }

    @Test fun `timeout flag and deadline both time out`() = runTest {
        router.values["ussd_write_flag"] = "4"
        assertEquals(UssdState.TIMEOUT, client.ussdSend("*1#", fast).state)
        router.values["ussd_write_flag"] = "15"
        assertEquals(UssdState.TIMEOUT, client.ussdSend("*1#", fast).state)
    }

    @Test fun `error flag carries its meaning`() = runTest {
        router.values["ussd_write_flag"] = "1"
        assertEquals(UssdResult("no service", UssdState.ERROR), client.ussdSend("*1#", fast))
    }

    @Test fun `a different USSD API fails loudly`() = runTest {
        router.answer("ussd_write_flag", "{}")
        assertFails<UssdFailed> { client.ussdSend("*1#", fast) }
    }

    @Test fun `cancel posts cancel`() = runTest {
        client.ussdCancel()
        assertEquals("ussd_cancel", router.postFields(0)["USSD_operator"])
    }
}
