package dev.zlt.companion.data

import dev.zlt.companion.net.RouterMock
import dev.zlt.companion.net.ZltClient
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInRecoveryTest {
    private val router = RouterMock().apply {
        values += mapOf("random_login" to "12345678", "get_token" to "", "network_type" to "LTE", "rssi" to "-60")
    }
    private val repository = RouterRepository(
        credentialsProvider = { router.credentials() },
        clientFactory = { ZltClient(it, timeoutSeconds = 5) },
    )

    @After fun tearDown() = router.close()

    private fun loginPosts() = router.postsSeen.count { it.contains("goformId=LOGIN") }

    @Test fun `polling never retries a rejected password, Try again does once`() = runTest {
        router.values["psw_fail_num_str"] = "5"
        router.queuePost("3")
        router.queuePost("0")

        val first = repository.snapshot().status
        assertFalse(first.authed)
        assertEquals(LoginIssue.WRONG_PASSWORD, first.loginIssue)
        repeat(3) { repository.snapshot() }
        assertEquals("polls must not spend attempts on a rejected password", 1, loginPosts())

        repository.reset()
        assertTrue(repository.snapshot().status.authed)
        assertEquals(2, loginPosts())
    }

    @Test fun `the last attempt is spent only when the user asks`() = runTest {
        router.values["psw_fail_num_str"] = "1"
        router.queuePost("0")

        val polled = repository.snapshot().status
        assertEquals(LoginIssue.LOCKED, polled.loginIssue)
        assertEquals(1, polled.attemptsLeft)
        repository.snapshot()
        assertEquals("a poll must never use the last attempt", 0, loginPosts())

        repository.reset()
        assertTrue(repository.snapshot().status.authed)
        assertEquals(1, loginPosts())
    }

    @Test fun `nothing is tried with no attempts left, even on request`() = runTest {
        router.values["psw_fail_num_str"] = "0"
        repository.reset()
        assertEquals(LoginIssue.LOCKED, repository.snapshot().status.loginIssue)
        assertEquals(0, loginPosts())
    }
}
