package com.ignacio.cofre.accounts

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.BuildConfig
import com.ignacio.cofre.Samples
import com.ignacio.cofre.kit.accounts.AccountError
import com.ignacio.cofre.kit.accounts.AccountStore
import com.ignacio.cofre.kit.accounts.AuthMode
import com.ignacio.cofre.kit.accounts.MinecraftAccounts
import com.ignacio.cofre.kit.common.Kit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AccountsTest {
    private val server = MockWebServer()
    private val context: Application get() = ApplicationProvider.getApplicationContext()
    private var clock = 1_000_000L

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun endpoints() = MinecraftAccounts.Endpoints(
        authorize = server.url("/authorize").toString(), token = server.url("/token").toString(), xbox = server.url("/xbox").toString(),
        xsts = server.url("/xsts").toString(), minecraft = server.url("/login").toString(), entitlements = server.url("/entitlements").toString(),
        profile = server.url("/profile").toString(),
    )
    private fun accounts(clientId: String): Pair<AppGraph, Accounts> {
        val graph = Samples.graph(seeded = false, clientId = clientId)
        return graph to Accounts(graph, endpoints(), now = { clock })
    }
    private fun enqueue(vararg bodies: String) = bodies.forEach { server.enqueue(MockResponse(body = it)) }
    private fun xbox(token: String) = """{"Token":"$token","DisplayClaims":{"xui":[{"uhs":"user-hash"}]}}"""
    private val minecraftToken = """{"access_token":"minecraft-secret","expires_in":86400}"""
    private fun liveSignIn(id: String = "uuid1", name: String = "Player") = enqueue(
        """{"access_token":"msa-secret","refresh_token":"refresh-secret","expires_in":3600}""", xbox("x"), xbox("y"), minecraftToken, """{"id":"$id","name":"$name"}""",
    )
    private fun pending(graph: AppGraph): Accounts.Pending? = graph.vault.get(Accounts.PENDING)?.let { Kit.json.decodeFromString<Accounts.Pending>(it) }
    private fun idleUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(10)
        }
    }

    @Test fun onlyATokenRejectionSignsOut() {
        assertTrue(Accounts.refreshRejected(AccountError.TokenRejected("invalid_grant")))
        for (e in listOf(AccountError.Http("Microsoft", 400), AccountError.Http("Microsoft", 503), AccountError.Http("Xbox", 401), AccountError.NoMinecraft)) {
            assertFalse(Accounts.refreshRejected(e), "$e keeps the refresh token")
        }
    }

    @Test fun theManifestRedirectMatchesTheKit() {
        assertEquals(BuildConfig.MICROSOFT_REDIRECT_URI, AuthMode.callbackUri(BuildConfig.MICROSOFT_CLIENT_ID))
    }

    @Test fun sessionNeverPrintsItsToken() {
        val session = Accounts.Session("Player", "uuid", "token-secret", offline = false)
        assertFalse(session.toString().contains("secret")); assertFalse(session.toString().contains("Player"))
    }

    @Test fun signInRunsOnceAtATime() {
        val (graph, accounts) = accounts("9a8b7c6d-1111-2222-3333-444455556666")
        accounts.begin(context)
        assertEquals(Accounts.SignIn.Waiting, accounts.signIn); assertTrue(accounts.busy)
        val first = assertNotNull(pending(graph)); assertNotNull(first.verifier)
        val opened = assertNotNull(shadowOf(context).nextStartedActivity).data!!
        assertEquals(first.state, opened.getQueryParameter("state")); assertEquals("S256", opened.getQueryParameter("code_challenge_method"))
        accounts.begin(context, promptSelectAccount = true)
        assertEquals(first, pending(graph), "a second tap doesn't start another sign-in")
        assertNull(shadowOf(context).nextStartedActivity)
        accounts.onResume() // the browser closed without a redirect
        assertEquals(Accounts.SignIn.Idle, accounts.signIn); assertEquals(first, pending(graph), "a late redirect still lands")
        accounts.begin(context, promptSelectAccount = true)
        assertEquals("select_account", shadowOf(context).nextStartedActivity.data!!.getQueryParameter("prompt"))
    }

    @Test fun unconfiguredBuildSaysSoWithoutOpeningTheBrowser() {
        val (graph, accounts) = accounts("")
        accounts.begin(context)
        assertIs<Accounts.SignIn.Failed>(accounts.signIn).also { assertFalse(it.canRetry) }
        assertNull(pending(graph)); assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test fun entraRedirectNeedsTheStateItSent() {
        val (graph, accounts) = accounts("9a8b7c6d-1111-2222-3333-444455556666")
        accounts.begin(context)
        val state = pending(graph)!!.state
        assertFalse(accounts.complete(Uri.parse("cofre://auth?error=access_denied&state=other")))
        assertFalse(accounts.complete(Uri.parse("cofre://auth?code=x")), "Entra always echoes state")
        assertFalse(accounts.complete(Uri.parse("cofre://elsewhere?code=x&state=$state")))
        assertNotNull(pending(graph)); assertEquals(Accounts.SignIn.Waiting, accounts.signIn)
        assertTrue(accounts.complete(Uri.parse("cofre://auth?error=access_denied&state=$state")))
        assertNull(pending(graph)); assertIs<Accounts.SignIn.Failed>(accounts.signIn)
        assertFalse(accounts.complete(Uri.parse("cofre://auth?error=access_denied&state=$state")), "consumed once")
        assertEquals(0, server.requestCount)
    }

    @Test fun liveRedirectWithoutStateSignsInAndSelectsTheAccount() {
        val (graph, accounts) = accounts(LIVE_ID)
        assertEquals("ms-xal-$LIVE_ID://auth", accounts.callbackUri)
        accounts.begin(context)
        assertNull(pending(graph)!!.verifier, "Live XAL has no PKCE")
        assertFalse(accounts.complete(Uri.parse("cofre://auth?code=abc")), "only its own ms-xal scheme")
        liveSignIn()
        assertTrue(accounts.complete(Uri.parse("ms-xal-$LIVE_ID://auth?code=abc")))
        assertEquals(Accounts.SignIn.Working, accounts.signIn)
        assertFalse(accounts.complete(Uri.parse("ms-xal-$LIVE_ID://auth?code=abc")), "a duplicate redirect is ignored")
        idleUntil { accounts.signIn != Accounts.SignIn.Working }
        assertEquals(Accounts.SignIn.Done("Player"), accounts.signIn)
        assertEquals("uuid1", accounts.selected?.account?.id); assertTrue(accounts.ready)
        assertEquals("refresh-secret", graph.vault.get(Accounts.refreshKey("uuid1")))
        assertEquals("minecraft-secret", graph.vault.get(Accounts.accessKey("uuid1")))
        assertNull(pending(graph))
        val token = server.takeRequest()
        assertEquals("GET", token.method); assertEquals("abc", token.url.queryParameter("code"))
    }

    @Test fun liveRedirectWithAnEchoedStateMustMatch() {
        val (graph, accounts) = accounts(LIVE_ID)
        accounts.begin(context)
        assertFalse(accounts.complete(Uri.parse("ms-xal-$LIVE_ID://auth?code=abc&state=forged")))
        assertNotNull(pending(graph))
    }

    @Test fun aStaleSignInExpires() {
        val (graph, accounts) = accounts(LIVE_ID)
        accounts.begin(context)
        clock += Accounts.PENDING_TTL_MS + 1
        assertTrue(accounts.complete(Uri.parse("ms-xal-$LIVE_ID://auth?code=abc")))
        assertIs<Accounts.SignIn.Failed>(accounts.signIn); assertNull(pending(graph)); assertEquals(0, server.requestCount)
    }

    @Test fun signingInAgainAsSomeoneElseKeepsTheOriginal() {
        val (graph, accounts) = accounts(LIVE_ID)
        AccountStore(graph.home).save("original", "Steve", microsoft = true)
        accounts.refresh()
        assertTrue(accounts.entries.single().signedOut)
        accounts.begin(context, reauthAccountId = "original")
        liveSignIn(id = "intruder", name = "Alex")
        accounts.complete(Uri.parse("ms-xal-$LIVE_ID://auth?code=abc"))
        idleUntil { accounts.signIn != Accounts.SignIn.Working }
        val done = assertIs<Accounts.SignIn.Done>(accounts.signIn); assertNotNull(done.notice)
        assertEquals(listOf("original"), accounts.entries.map { it.account.id })
        assertNull(graph.vault.get(Accounts.refreshKey("intruder")))
    }

    @Test fun aFailedSignInIsRetryable() {
        val (_, accounts) = accounts(LIVE_ID)
        accounts.begin(context)
        enqueue("""{"access_token":"msa","refresh_token":"r","expires_in":3600}""")
        server.enqueue(MockResponse(code = 401, body = """{"XErr":2148916238}"""))
        accounts.complete(Uri.parse("ms-xal-$LIVE_ID://auth?code=abc"))
        idleUntil { accounts.signIn != Accounts.SignIn.Working }
        val failed = assertIs<Accounts.SignIn.Failed>(accounts.signIn); assertTrue(failed.canRetry); assertTrue(failed.message.contains("child"))
        accounts.retry(context)
        assertEquals(Accounts.SignIn.Waiting, accounts.signIn)
    }

    private fun savedMicrosoftAccount(graph: AppGraph, accounts: Accounts) {
        AccountStore(graph.home).save("uuid1", "Player", microsoft = true)
        graph.vault.setAll(mapOf(Accounts.refreshKey("uuid1") to "old-refresh", Accounts.accessKey("uuid1") to "stale", Accounts.expiryKey("uuid1") to "0"))
        accounts.select("uuid1")
    }

    @Test fun aRejectedRefreshSignsOutButAnOutageDoesNot() = runBlocking {
        val (graph, accounts) = accounts(LIVE_ID)
        savedMicrosoftAccount(graph, accounts)
        server.enqueue(MockResponse(code = 503))
        assertFailsWith<IllegalStateException> { accounts.session() }
        assertEquals("old-refresh", graph.vault.get(Accounts.refreshKey("uuid1")))
        assertFalse(accounts.selected!!.signedOut)
        server.enqueue(MockResponse(code = 400, body = """{"error":"invalid_grant"}"""))
        assertFailsWith<IllegalStateException> { accounts.session() }
        assertNull(graph.vault.get(Accounts.refreshKey("uuid1")))
        assertTrue(accounts.selected!!.signedOut); assertFalse(accounts.ready)
    }

    @Test fun aRotatedRefreshTokenSurvivesALaterFailure() = runBlocking {
        val (graph, accounts) = accounts(LIVE_ID)
        savedMicrosoftAccount(graph, accounts)
        enqueue("""{"access_token":"msa","refresh_token":"rotated","expires_in":3600}""")
        server.enqueue(MockResponse(code = 503))
        assertFailsWith<IllegalStateException> { accounts.session() }
        assertEquals("rotated", graph.vault.get(Accounts.refreshKey("uuid1")))
        enqueue("""{"access_token":"msa","expires_in":3600}""", xbox("x"), xbox("y"), minecraftToken, """{"id":"uuid1","name":"Player"}""")
        val session = accounts.session()
        assertEquals("minecraft-secret", session.accessToken); assertEquals("rotated", graph.vault.get(Accounts.refreshKey("uuid1")))
        assertEquals("minecraft-secret", accounts.session().accessToken, "a fresh token needs no network")
        assertEquals(7, server.requestCount)
    }

    @Test fun selectionSkipsASignedOutAccountWhenAnotherCanPlay() {
        val (graph, accounts) = accounts(LIVE_ID)
        val store = AccountStore(graph.home)
        store.save("gone", "Gone", microsoft = true)
        store.save("ok", "Ok", microsoft = true)
        graph.vault.set(Accounts.refreshKey("ok"), "r")
        accounts.select("gone")
        assertEquals("ok", accounts.selected?.account?.id); assertTrue(accounts.ready)
        graph.vault.set(Accounts.refreshKey("ok"), null)
        accounts.refresh()
        assertEquals("gone", accounts.selected?.account?.id); assertFalse(accounts.ready)
    }

    private companion object {
        /** A made-up 16-hex Live ID: never a real client ID in source. */
        const val LIVE_ID = "00000000abcd1234"
    }
}
