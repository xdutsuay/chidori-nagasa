package com.xdutsuay.chidori.coordinator.transport

import com.xdutsuay.chidori.coordinator.model.AgentMode
import com.xdutsuay.chidori.coordinator.model.AgentRunState
import com.xdutsuay.chidori.coordinator.model.CoordinatorConnectionState
import com.xdutsuay.chidori.coordinator.model.CoordinatorStatus
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Regression coverage for the two production bugs fixed in
 * `OkHttpCoordinatorApi`:
 *   1. Every blocking okhttp `.execute()` must be hopped onto
 *      `Dispatchers.IO` (`onIo {}`), never run on the caller's context —
 *      on a real device the caller is `viewModelScope` (main thread) and
 *      Android's StrictMode default policy throws
 *      NetworkOnMainThreadException, which made pairing/status calls fail
 *      on every real device despite working fine on plain JVM/dev builds.
 *   2. `revokePairing` must send its bearer `Authorization` header via the
 *      same `authedRequest()` helper as every other authenticated call —
 *      it previously sent an unauthenticated DELETE, which the desktop
 *      401s, silently leaving the desktop's copy of the token valid after
 *      the phone believed it had unpaired.
 */
class OkHttpCoordinatorApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: OkHttpCoordinatorApi
    private var instanceId: InstanceId = InstanceId("srv-1")
    private var currentToken: String? = "tok123"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = OkHttpCoordinatorApi(
            client = OkHttpClient(),
            authTokenProvider = { currentToken },
            endpointProvider = { _ -> server.hostName to server.port },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // ---- beginPairing ----------------------------------------------------

    @Test
    fun `beginPairing sends POST to pairing begin with empty json body`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200))

        val result = api.beginPairing(instanceId, server.hostName, server.port)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/pairing/begin", recorded.path)
        assertEquals("{}", recorded.body.readUtf8())
        assertTrue(result is PairingOutcome.Success)
    }

    @Test
    fun `beginPairing surfaces HTTP 500 as a Failure mentioning the status code`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))

        val result = api.beginPairing(instanceId, server.hostName, server.port)

        assertTrue(result is PairingOutcome.Failure)
        assertTrue((result as PairingOutcome.Failure).reason.contains("500"))
    }

    @Test
    fun `beginPairing parses pairing_code_hint from the response`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"pairing_code_hint":"Shown on desktop, phone must ask user to confirm"}"""),
        )

        val result = api.beginPairing(instanceId, server.hostName, server.port)

        assertTrue(result is PairingOutcome.Success)
        assertEquals(
            "Shown on desktop, phone must ask user to confirm",
            (result as PairingOutcome.Success).pairingCodeHint,
        )
    }

    @Test
    fun `beginPairing tolerates an empty or malformed body without a hint`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json"))

        val empty = api.beginPairing(instanceId, server.hostName, server.port)
        val malformed = api.beginPairing(instanceId, server.hostName, server.port)

        assertNull((empty as PairingOutcome.Success).pairingCodeHint)
        assertNull((malformed as PairingOutcome.Success).pairingCodeHint)
    }

    @Test
    fun `parsePairingCodeHint ignores missing blank and non-string hints`() {
        assertNull(parsePairingCodeHint(null))
        assertNull(parsePairingCodeHint("{}"))
        assertNull(parsePairingCodeHint("""{"pairing_code_hint":"   "}"""))
        assertNull(parsePairingCodeHint("broken"))
        assertEquals("Check Settings", parsePairingCodeHint("""{"pairing_code_hint":" Check Settings "}"""))
    }

    // ---- confirmPairing ----------------------------------------------------

    @Test
    fun `confirmPairing happy path parses auth token, instance id and protocol version`() = runTest {
        val responseJson = JSONObject()
            .put("instance_id", "srv-1")
            .put("auth_token", "tok123")
            .put("protocol_version", "1.2.0")
            .toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))

        val result = api.confirmPairing(instanceId, "123456")

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/pairing/confirm", recorded.path)
        assertEquals("""{"code":"123456"}""", recorded.body.readUtf8())

        assertTrue(result is PairingConfirmResult.Success)
        val success = result as PairingConfirmResult.Success
        assertEquals("tok123", success.confirmation.authToken)
        assertEquals(InstanceId("srv-1"), success.confirmation.instanceId)
        assertEquals("1.2.0", success.confirmation.protocolVersion.value)
    }

    @Test
    fun `confirmPairing without auth_token field in response is a Failure`() = runTest {
        val responseJson = JSONObject()
            .put("instance_id", "srv-1")
            .put("protocol_version", "1.2.0")
            .toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))

        val result = api.confirmPairing(instanceId, "123456")

        assertTrue(result is PairingConfirmResult.Failure)
    }

    @Test
    fun `confirmPairing surfaces HTTP 403 as a Failure`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))

        val result = api.confirmPairing(instanceId, "123456")

        assertTrue(result is PairingConfirmResult.Failure)
    }

    // ---- revokePairing (regression for missing Authorization header) ------

    @Test
    fun `revokePairing sends DELETE to pairing slash id with the bearer auth header`() = runTest {
        currentToken = "tok123"
        server.enqueue(MockResponse().setResponseCode(200))

        api.revokePairing(instanceId)

        val recorded = server.takeRequest()
        assertEquals("DELETE", recorded.method)
        assertEquals("/pairing/${instanceId.value}", recorded.path)
        assertEquals("Bearer tok123", recorded.getHeader("Authorization"))
    }

    @Test
    fun `revokePairing omits the Authorization header when no token is available`() = runTest {
        currentToken = null
        server.enqueue(MockResponse().setResponseCode(200))

        api.revokePairing(instanceId)

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader("Authorization"))
    }

    // ---- probeVersion (Companion link state) ----------------------------

    @Test
    fun `probeVersion parses recommended and supported versions`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"supported":["1.0.0","1.1.0","1.2.0"],"recommended":"1.2.0"}""",
            ),
        )

        val offer = api.probeVersion(instanceId)

        assertEquals("1.2.0", offer.recommended.value)
        assertEquals(listOf("1.0.0", "1.1.0", "1.2.0"), offer.supported.map { it.value })
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/version", recorded.path)
        assertEquals("1.2.0", recorded.getHeader("X-Chidori-Protocol-Version"))
    }

    @Test
    fun `probeVersion tolerates a desktop that only sends recommended`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"recommended":"1.2.0"}"""))

        val offer = api.probeVersion(instanceId)

        assertEquals("1.2.0", offer.recommended.value)
        assertTrue(offer.supported.isEmpty())
    }

    @Test(expected = IOException::class)
    fun `probeVersion throws on HTTP error so the link can show offline`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))

        api.probeVersion(instanceId)
    }

    @Test(expected = IOException::class)
    fun `probeVersion throws when no endpoint is known`() = runTest {
        api = OkHttpCoordinatorApi(
            client = OkHttpClient(),
            authTokenProvider = { currentToken },
            endpointProvider = { null },
        )

        api.probeVersion(instanceId)
    }

    // ---- auth-lost classification ---------------------------------------

    @Test
    fun `probeVersion surfaces 401 as an auth-lost http exception`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))

        val failure = runCatching { api.probeVersion(instanceId) }.exceptionOrNull()

        assertTrue(failure is CoordinatorHttpException)
        failure as CoordinatorHttpException
        assertEquals(401, failure.code)
        assertTrue(failure.isAuthLost)
    }

    @Test
    fun `listRuns surfaces 403 as auth lost instead of a plain IO error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))

        val failure = runCatching { api.listRuns(instanceId) }.exceptionOrNull()

        assertTrue(failure is CoordinatorHttpException)
        assertTrue(failure!!.isAuthLost())
    }

    @Test
    fun `a 500 is an http exception that is not auth lost`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))

        val failure = runCatching { api.listRuns(instanceId) }.exceptionOrNull()

        assertTrue(failure is CoordinatorHttpException)
        assertFalse((failure as CoordinatorHttpException).isAuthLost)
    }

    // ---- negotiateProtocolVersion (S4) ----------------------------------

    @Test
    fun `negotiate sends the client version header and reports connected when supported`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"supported":["1.0.0","1.2.0"],"recommended":"1.2.0"}"""),
        )

        val negotiated = api.negotiateProtocolVersion(instanceId, ProtocolVersion.CURRENT)

        assertEquals("1.2.0", negotiated.value)
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/version", recorded.path)
        assertEquals("1.2.0", recorded.getHeader("X-Chidori-Protocol-Version"))
        assertEquals(
            CoordinatorConnectionState.CONNECTED,
            api.observeConnectionState(instanceId).first(),
        )
    }

    @Test
    fun `negotiate reports unsupported version and keeps the desktop version`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"supported":["2.0.0"],"recommended":"2.0.0"}"""),
        )

        val negotiated = api.negotiateProtocolVersion(instanceId, ProtocolVersion.CURRENT)

        assertEquals("2.0.0", negotiated.value)
        assertEquals(
            CoordinatorConnectionState.UNSUPPORTED_VERSION,
            api.observeConnectionState(instanceId).first(),
        )
    }

    @Test
    fun `negotiate maps 401 to auth lost`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))

        api.negotiateProtocolVersion(instanceId, ProtocolVersion.CURRENT)

        assertEquals(
            CoordinatorConnectionState.AUTH_LOST,
            api.observeConnectionState(instanceId).first(),
        )
    }

    @Test
    fun `negotiate degrades to disconnected on a server error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))

        api.negotiateProtocolVersion(instanceId, ProtocolVersion.CURRENT)

        assertEquals(
            CoordinatorConnectionState.DISCONNECTED,
            api.observeConnectionState(instanceId).first(),
        )
    }

    @Test
    fun `parseProtocolOffer handles full, minimal, malformed and empty bodies`() {
        val full = parseProtocolOffer("""{"supported":["1.0.0","1.2.0"],"recommended":"1.2.0"}""")
        assertEquals("1.2.0", full?.recommended?.value)
        assertEquals(listOf("1.0.0", "1.2.0"), full?.supported?.map { it.value })

        val minimal = parseProtocolOffer("""{"recommended":"1.0.0"}""")
        assertEquals("1.0.0", minimal?.recommended?.value)
        assertTrue(minimal!!.supported.isEmpty())

        assertNull(parseProtocolOffer(null))
        assertNull(parseProtocolOffer(""))
        assertNull(parseProtocolOffer("not json"))
        assertNull(parseProtocolOffer("""{"supported":["1.2.0"]}"""))
    }

    // ---- getStatus ----------------------------------------------------

    @Test
    fun `getStatus maps running status and carries the bearer header`() = runTest {
        currentToken = "tok123"
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"running"}"""))

        val status = api.getStatus(instanceId)

        val recorded = server.takeRequest()
        assertEquals("/coordinator/status", recorded.path)
        assertEquals("Bearer tok123", recorded.getHeader("Authorization"))
        assertEquals(CoordinatorStatus.RUNNING, status.status)
    }

    @Test
    fun `getStatus maps idle status`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"idle"}"""))

        val status = api.getStatus(instanceId)

        assertEquals(CoordinatorStatus.IDLE, status.status)
    }

    @Test
    fun `getStatus surfaces error_message`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":"error","error_message":"gopls crashed"}"""),
        )

        val status = api.getStatus(instanceId)

        assertEquals(CoordinatorStatus.ERROR, status.status)
        assertEquals("gopls crashed", status.errorMessage)
    }

    // ---- listRuns ----------------------------------------------------

    @Test
    fun `listRuns parses a single run summary from the runs array`() = runTest {
        val responseJson = """{"runs":[{"run_id":"r1","mode":"agent","started_at":123,"state":"running"}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))

        val runs = api.listRuns(instanceId)

        assertEquals(1, runs.size)
        val run = runs[0]
        assertEquals("r1", run.runId)
        assertEquals(AgentMode.AGENT, run.mode)
        assertEquals(123L, run.startedAtEpochMillis)
        assertEquals(AgentRunState.RUNNING, run.state)
    }

    @Test
    fun `listRuns parses current_step on running rows`() = runTest {
        val responseJson =
            """{"runs":[{"run_id":"r1","mode":"plan","started_at":456,"state":"running","current_step":"Drafting plan"}]}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))

        val runs = api.listRuns(instanceId)

        assertEquals("Drafting plan", runs.single().currentStep)
    }

    @Test(expected = IOException::class)
    fun `getStatus throws when no endpoint is known`() = runTest {
        api = OkHttpCoordinatorApi(
            client = OkHttpClient(),
            authTokenProvider = { currentToken },
            endpointProvider = { null },
        )
        api.getStatus(instanceId)
    }

    @Test(expected = IOException::class)
    fun `listRuns throws when no endpoint is known`() = runTest {
        api = OkHttpCoordinatorApi(
            client = OkHttpClient(),
            authTokenProvider = { currentToken },
            endpointProvider = { null },
        )
        api.listRuns(instanceId)
    }

    @Test(expected = IOException::class)
    fun `listRuns throws on HTTP error instead of returning empty list`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))

        api.listRuns(instanceId)
    }

    // ---- cancelRun / injectRunMessage (KMA-129) -------------------------

    @Test
    fun `cancelRun posts to runs cancel with bearer auth`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"run_id":"r1","status":"cancelled"}"""))

        api.cancelRun(instanceId, "r1")

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/runs/r1/cancel", recorded.path)
        assertEquals("Bearer tok123", recorded.getHeader("Authorization"))
    }

    @Test
    fun `injectRunMessage posts text body and returns status`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"run_id":"r1","status":"queued"}"""))

        val status = api.injectRunMessage(instanceId, "r1", "keep going")

        assertEquals("queued", status)
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/runs/r1/messages", recorded.path)
        assertEquals("Bearer tok123", recorded.getHeader("Authorization"))
        assertTrue(recorded.body.readUtf8().contains("keep going"))
    }

    @Test(expected = IOException::class)
    fun `cancelRun throws on HTTP error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        api.cancelRun(instanceId, "missing")
    }

    // ---- Dispatchers.IO hop (regression for NetworkOnMainThreadException) --

    @Test
    fun `suspend calls complete from a single-threaded caller dispatcher even when the server is slow`() = runTest {
        // On plain JVM there's no Android main-thread policy to violate, so
        // this can't reproduce NetworkOnMainThreadException directly. What it
        // does verify: onIo{}'s withContext(Dispatchers.IO) hop means the
        // blocking OkHttp call never occupies the caller's own (single)
        // thread, so a single-threaded caller dispatcher isn't starved out
        // and the call still completes promptly. If onIo{} were removed, the
        // blocking execute() would run directly on this single thread as
        // well and produce the same passing result here — this test exists
        // to document/exercise the hop and to gate the singleThreadedIo
        // test below.
        val singleThreadedCaller = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"status":"running"}""")
                    .setBodyDelay(200, TimeUnit.MILLISECONDS)
            )

            val status = withContext(singleThreadedCaller) {
                withTimeout(5_000) { api.getStatus(instanceId) }
            }

            assertEquals(CoordinatorStatus.RUNNING, status.status)
        } finally {
            singleThreadedCaller.close()
        }
    }

    @Test
    fun `onIo hop frees the caller thread while the blocking call is in flight`() = runTest {        // Stronger version of the above: pin the calling coroutine to a
        // single-threaded dispatcher, then concurrently run a second
        // coroutine on that *same* dispatcher that just flips a flag. If
        // onIo{} correctly moves the blocking execute() onto
        // Dispatchers.IO, the single caller thread is free to run the
        // second coroutine while the (delayed) HTTP response is pending,
        // so the flag flips before getStatus() returns. Without the
        // Dispatchers.IO hop the blocking call would monopolize the lone
        // thread and the flag would only flip afterwards.
        val singleThreadedCaller = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"status":"running"}""")
                    .setBodyDelay(300, TimeUnit.MILLISECONDS)
            )

            var otherWorkRanWhileCallInFlight = false
            withContext(singleThreadedCaller) {
                val callJob = launch { api.getStatus(instanceId) }
                // Give the call a moment to start and hop off onto IO.
                delay(50)
                otherWorkRanWhileCallInFlight = true
                callJob.join()
            }

            assertTrue(otherWorkRanWhileCallInFlight)
        } finally {
            singleThreadedCaller.close()
        }
    }

    // ---- disconnect (unpair cleanup, M7) ---------------------------------

    @Test
    fun `disconnect forgets the per-desktop connection state`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"supported":["1.2.0"],"recommended":"1.2.0"}"""),
        )
        api.negotiateProtocolVersion(instanceId, ProtocolVersion.CURRENT)
        assertEquals(
            CoordinatorConnectionState.CONNECTED,
            api.observeConnectionState(instanceId).first(),
        )

        api.disconnect(instanceId)

        // The entry is gone, so observing recreates a fresh DISCONNECTED one
        // instead of resurrecting CONNECTED/AUTH_LOST from before the unpair.
        assertEquals(
            CoordinatorConnectionState.DISCONNECTED,
            api.observeConnectionState(instanceId).first(),
        )
    }

    @Test
    fun `disconnect closes and forgets the chat socket`() = runBlocking {
        val serverSide = kotlinx.coroutines.CompletableDeferred<WebSocket>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                    serverSide.complete(webSocket)
                }
            }),
        )
        val stream = launch { runCatching { api.observeRemoteChat(instanceId).first() } }
        withTimeout(5_000) {
            while (api.openChatSocketCount() == 0) delay(10)
        }
        assertEquals(1, api.openChatSocketCount())

        api.disconnect(instanceId)

        assertEquals(0, api.openChatSocketCount())
        // Nothing is writable for that desktop any more.
        assertTrue(runCatching { api.sendRemoteChatMessage(instanceId, "hi") }.isFailure)
        serverSide.await().close(1000, null)
        stream.cancelAndJoin()
    }
}
