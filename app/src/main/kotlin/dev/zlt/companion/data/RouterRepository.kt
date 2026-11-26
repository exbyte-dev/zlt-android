package dev.zlt.companion.data

import dev.zlt.companion.net.DemoTransport
import dev.zlt.companion.net.LockedOut
import dev.zlt.companion.net.LoginFailed
import dev.zlt.companion.net.NetworkMode
import dev.zlt.companion.net.RouterCredentials
import dev.zlt.companion.net.RouterRejected
import dev.zlt.companion.net.SmsMessage
import dev.zlt.companion.net.UssdResult
import dev.zlt.companion.net.smsDelete
import dev.zlt.companion.net.smsList
import dev.zlt.companion.net.smsMarkRead
import dev.zlt.companion.net.smsSend
import dev.zlt.companion.net.ussdCancel
import dev.zlt.companion.net.ussdReply
import dev.zlt.companion.net.ussdSend
import dev.zlt.companion.net.ZltClient
import dev.zlt.companion.net.ZltProtocol
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One poll's worth of everything the screen shows. */
data class RouterSnapshot(
    val status: RouterStatus,
    /** Null when there was no session to read it with. */
    val mode: NetModeState?,
)

/**
 * Owns the [ZltClient] and turns raw key/value reads into the app's models.
 *
 * The client is rebuilt whenever the saved credentials change, which also drops
 * the session cookie — the old one belongs to a different router.
 *
 * Takes a credentials provider rather than a [SettingsStore] so the whole class
 * is exercisable on the JVM against a mock router. Use [from] to build one
 * backed by the real settings.
 */
class RouterRepository(
    private val credentialsProvider: suspend () -> RouterCredentials,
    private val clientFactory: (RouterCredentials) -> ZltClient = { ZltClient(it) },
) {

    private val mutex = Mutex()
    private var cachedClient: ZltClient? = null
    private var cachedCredentials: RouterCredentials? = null

    // The credentials read happens inside the lock so that it and the factory
    // call are atomic with respect to each other. [from] relies on that: it
    // passes demo-ness from one to the other, and an interleaved caller would
    // otherwise be able to pair one poll's flag with another poll's credentials.
    /** Set by [reset]: the next client may spend the router's last attempt. */
    private var userAskedToSignIn = false

    /**
     * Drops the client, and with it any remembered refusal, so the next poll
     * signs in afresh. For a sign-in the user asked for (saving settings, Try
     * again): re-saving the *same* password must still get one more attempt,
     * which comparing credentials alone would never give it.
     */
    suspend fun reset() = mutex.withLock {
        cachedClient = null
        cachedCredentials = null
        userAskedToSignIn = true
    }

    private suspend fun client(): ZltClient = mutex.withLock {
        val credentials = credentialsProvider()
        val existing = cachedClient
        if (existing != null && cachedCredentials == credentials) {
            existing
        } else {
            clientFactory(credentials).also {
                cachedClient = it
                cachedCredentials = credentials
                if (userAskedToSignIn) {
                    it.allowOneLastAttempt()
                    userAskedToSignIn = false
                }
            }
        }
    }

    /**
     * One poll: signal, connection state and configured mode together.
     *
     * The status keys and the network-mode keys go out as a single `proc_get`.
     * They are all plain scalar keys and `multi_data` already joins as many as
     * are asked for, so there is no protocol reason to make two round trips —
     * and making two was a real bug. Reading the mode only on first load meant
     * a mode changed from the router's own web UI never appeared here, which
     * looks exactly like the app misreporting the signal.
     *
     * Falling back to the open keys when login fails is ported from cli.py:
     * losing RSRP, band and SNR still leaves a usable RSSI reading, which beats
     * an error screen. The mode is unreadable without a session, so it comes
     * back null there rather than stale.
     */
    suspend fun snapshot(): RouterSnapshot {
        val client = client()
        var note: String? = null
        var issue: LoginIssue? = null
        var attemptsLeft: Int? = null
        val full = try {
            client.ensureSession()
            client.get(
                *(ZltProtocol.OPEN_KEYS + ZltProtocol.AUTHED_KEYS + ZltProtocol.NET_KEYS)
                    .toTypedArray(),
            )
        } catch (e: LoginFailed) {
            note = e.message
            issue = if (e.rejected) LoginIssue.WRONG_PASSWORD else LoginIssue.OTHER
            null
        } catch (e: LockedOut) {
            note = e.message
            issue = LoginIssue.LOCKED
            attemptsLeft = e.attemptsRemaining
            null
        }

        if (full == null) {
            val open = client.get(*ZltProtocol.OPEN_KEYS.toTypedArray())
            return RouterSnapshot(
                status = RouterStatus.from(open, authed = false, note = note)
                    .copy(loginIssue = issue, attemptsLeft = attemptsLeft),
                mode = null,
            )
        }

        // If the device answered the status keys but dropped the mode keys
        // entirely, it will not serve this many cmds in one read. Ask for them
        // separately rather than silently reporting no mode. Note the test for
        // *absence*: a key present but empty is a real answer ("nothing is
        // configured") and must not trigger a second round trip every poll.
        val mode = if (ZltProtocol.NET_KEYS.none { it in full }) {
            runCatching { client.get(*ZltProtocol.NET_KEYS.toTypedArray()) }
                .map { NetModeState.from(it) }
                .getOrNull()
        } else {
            NetModeState.from(full)
        }

        return RouterSnapshot(
            status = RouterStatus.from(full, authed = true, note = null),
            mode = mode,
        )
    }

    /**
     * Sets the network mode and reads back what actually stuck.
     *
     * Ported from `net_set` in zlt/cli.py, including the read-back: the device
     * accepting the write is not the same as the device having applied it, and
     * the returned state is what the router now reports rather than what we
     * asked for. Note this write answers `"success"`, not the `"0"` that LOGIN
     * uses.
     */
    suspend fun setMode(mode: NetworkMode): NetModeState {
        val client = client()
        val result = client.post(
            ZltProtocol.GOFORM_SET_BEARER,
            mapOf("BearerPreference" to mode.value),
        )
        if (result["result"] != ZltProtocol.RESULT_SUCCESS) {
            throw RouterRejected(
                "The router would not change the network mode " +
                    "(it answered \"${result["result"].orEmpty()}\").",
            )
        }
        return NetModeState.from(client.get(*ZltProtocol.NET_KEYS.toTypedArray()))
    }

    /**
     * Runs [block] against the current client. SMS and USSD go through here
     * so they share the status poll's client, and with it its session: a second
     * client would log in again and the device would end the first session.
     */
    suspend fun <T> withClient(block: suspend ZltClient.() -> T): T = client().block()

    suspend fun messages(): List<SmsMessage> = withClient { smsList() }

    suspend fun sendSms(number: String, text: String) = withClient { smsSend(number, text) }

    suspend fun markRead(ids: Collection<String>) = withClient { smsMarkRead(ids) }

    suspend fun deleteSms(ids: Collection<String>) = withClient { smsDelete(ids) }

    suspend fun ussdSend(code: String): UssdResult = withClient { ussdSend(code) }

    suspend fun ussdReply(text: String): UssdResult = withClient { ussdReply(text) }

    suspend fun ussdCancel() = withClient { ussdCancel() }

    companion object {
        /**
         * In demo mode every request is answered in-process by [DemoTransport],
         * so no traffic leaves the app and no router is needed. The seam is the
         * client's `baseClient`, which means everything above it — session,
         * parsing, this repository — behaves identically either way.
         */
        fun from(settingsStore: SettingsStore): RouterRepository {
            // Carried from the credentials read to the factory call, which
            // client() performs atomically under its lock.
            //
            // Deliberately not inferred by comparing against
            // DemoTransport.CREDENTIALS: someone whose router really is at
            // 192.168.0.1 with the password "demo" would then be shown sample
            // readings, with no banner to say so, as though they were real.
            var demo = false
            return RouterRepository(
                credentialsProvider = {
                    val settings = settingsStore.current()
                    demo = settings.demoMode
                    if (demo) DemoTransport.CREDENTIALS else settings.credentials()
                },
                clientFactory = { credentials ->
                    if (demo) {
                        ZltClient(credentials, baseClient = DemoTransport.okHttpClient())
                    } else {
                        ZltClient(credentials)
                    }
                },
            )
        }
    }
}
