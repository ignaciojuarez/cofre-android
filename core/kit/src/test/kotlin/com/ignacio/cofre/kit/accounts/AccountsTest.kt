package com.ignacio.cofre.kit.accounts

import com.ignacio.cofre.kit.common.Kit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.*

class AccountsTest {
    @TempDir lateinit var root: File
    private val msa = MinecraftAccounts.MsaToken("msa-secret", "refresh-secret", 3600)
    private fun endpoints(server: MockWebServer) = MinecraftAccounts.Endpoints(
        authorize = server.url("/authorize").toString(), token = server.url("/token").toString(), xbox = server.url("/xbox").toString(), xsts = server.url("/xsts").toString(), minecraft = server.url("/login").toString(), entitlements = server.url("/entitlements").toString(), profile = server.url("/profile").toString(),
    )
    private fun client(server: MockWebServer): MinecraftAccounts = MinecraftAccounts("caller-client", "cofre://oauth", endpoints = endpoints(server))
    private fun live(server: MockWebServer): MinecraftAccounts = MinecraftAccounts(LIVE_ID, endpoints = endpoints(server))
    private fun xbox(token: String): String = """{"Token":"$token","DisplayClaims":{"xui":[{"uhs":"user-hash"}]}}"""
    private val minecraftToken = """{"access_token":"minecraft-secret","expires_in":86400}"""
    private val profile = """{"id":"uuid","name":"Player"}"""
    private fun successChain(server: MockWebServer, entitlement: String = "game_minecraft") {
        listOf(xbox("xbox-secret"), xbox("xsts-secret"), minecraftToken, """{"items":[{"name":"$entitlement"}]}""", profile).forEach { server.enqueue(MockResponse(body = it)) }
    }
    private fun liveChain(server: MockWebServer) {
        listOf(xbox("xbox-secret"), xbox("xsts-secret"), minecraftToken, profile).forEach { server.enqueue(MockResponse(body = it)) }
    }

    @Test fun modeComesFromTheClientId() {
        assertEquals(AuthMode.LiveXal, AuthMode.forClientId("00000000AbCd1234"))
        assertEquals(AuthMode.EntraPkce, AuthMode.forClientId("9a8b7c6d-1111-2222-3333-444455556666"))
        assertEquals(AuthMode.EntraPkce, AuthMode.forClientId("00000000abcd123")) // 15 hex
        assertEquals(AuthMode.EntraPkce, AuthMode.forClientId(""))
        assertEquals("ms-xal-00000000abcd1234://auth", AuthMode.callbackUri("00000000AbCd1234"))
        assertEquals("cofre://auth", AuthMode.callbackUri("9a8b7c6d-1111-2222-3333-444455556666"))
    }

    @Test fun pkceMatchesRfc7636Vector() {
        val pkce = Pkce("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", pkce.challenge)
        assertEquals(43, Pkce().verifier.length); assertNotEquals(Pkce().verifier, Pkce().verifier)
        assertFailsWith<IllegalArgumentException> { Pkce("short") }
    }

    // Entra (Azure GUID) flow

    @Test fun entraAuthorizeUrlIncludesStateAndS256() {
        val url = MinecraftAccounts("client", "cofre://oauth").authorizeUrl("csrf-state", Pkce())
        assertEquals("login.live.com", url.host); assertEquals("csrf-state", url.queryParameter("state"))
        assertEquals("S256", url.queryParameter("code_challenge_method")); assertEquals("cofre://oauth", url.queryParameter("redirect_uri"))
        assertEquals("XboxLive.signin offline_access", url.queryParameter("scope"))
        assertNull(url.queryParameter("prompt")); assertNull(url.queryParameter("redirect_url"))
        assertEquals("select_account", MinecraftAccounts("client", "cofre://oauth").authorizeUrl("s", Pkce(), selectAccount = true).queryParameter("prompt"))
        assertFailsWith<IllegalArgumentException> { MinecraftAccounts("client", "cofre://oauth").authorizeUrl("s", null) }
    }
    @Test fun entraCodeExchangeUsesPkceWithoutSecret() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = """{"access_token":"access","refresh_token":"refresh","expires_in":3600}"""))
            val pkce = Pkce(); assertEquals("access", client(server).exchangeCode("auth-code", pkce).accessToken)
            val request = server.takeRequest(); val body = request.body!!.utf8()
            assertEquals("POST", request.method)
            assertTrue(body.contains("grant_type=authorization_code")); assertTrue(body.contains("code_verifier=${pkce.verifier}")); assertFalse(body.contains("client_secret"))
        }
    }
    @Test fun refreshKeepsPreviousRefreshTokenWhenNotRotated() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = """{"access_token":"new","expires_in":3600}"""))
            val token = client(server).refresh("previous")
            assertEquals("previous", token.refreshToken)
            val body = server.takeRequest().body!!.utf8(); assertTrue(body.contains("grant_type=refresh_token")); assertFalse(body.contains("code_verifier"))
        }
    }
    @Test fun entraChainUsesDPrefixedTicketMinecraftRelyingPartyAndBearer() = runBlocking {
        MockWebServer().use { server ->
            server.start(); successChain(server)
            val session = client(server).minecraft(msa); assertEquals("Player", session.profile.name)
            val xbox = Kit.json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            assertEquals("d=msa-secret", xbox.getValue("Properties").jsonObject.getValue("RpsTicket").jsonPrimitive.content)
            val xsts = Kit.json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            assertEquals("rp://api.minecraftservices.com/", xsts.getValue("RelyingParty").jsonPrimitive.content)
            val login = Kit.json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            assertEquals("XBL3.0 x=user-hash;xsts-secret", login.getValue("identityToken").jsonPrimitive.content)
            assertEquals("/entitlements", server.takeRequest().url.encodedPath)
            val profile = server.takeRequest(); assertEquals("/profile", profile.url.encodedPath); assertEquals("Bearer minecraft-secret", profile.headers["Authorization"])
            assertFalse(session.toString().contains("secret")); assertFalse(session.msa.toString().contains("secret")); assertFalse(session.minecraft.toString().contains("secret"))
        }
    }
    @Test fun entraWithoutMinecraftEntitlementIsTyped() = runBlocking {
        MockWebServer().use { server ->
            server.start(); successChain(server, "unrelated")
            assertEquals(AccountError.NoMinecraft, assertFailsWith<AccountError> { client(server).minecraft(msa) }); assertEquals(4, server.requestCount)
        }
    }

    // Live XAL (16-hex Live ID) flow, as Cofre iOS signs in

    @Test fun liveAuthorizeUrlMatchesCofreIos() {
        val url = MinecraftAccounts(LIVE_ID).authorizeUrl("csrf-state", null)
        assertEquals("/oauth20_authorize.srf", url.encodedPath)
        assertEquals(LIVE_ID, url.queryParameter("client_id")); assertEquals("code", url.queryParameter("response_type"))
        assertEquals("service::user.auth.xboxlive.com::MBI_SSL", url.queryParameter("scope"))
        assertEquals("https://login.live.com/oauth20_desktop.srf", url.queryParameter("redirect_url"))
        assertNull(url.queryParameter("redirect_uri")); assertNull(url.queryParameter("code_challenge"))
        assertEquals("csrf-state", url.queryParameter("state"))
        assertEquals("select_account", MinecraftAccounts(LIVE_ID).authorizeUrl("s", null, selectAccount = true).queryParameter("prompt"))
    }
    @Test fun liveTokenCallsAreGetsWithoutPkce() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse(body = """{"access_token":"access","refresh_token":"rotated","expires_in":3600}"""))
            server.enqueue(MockResponse(body = """{"access_token":"again","expires_in":3600}"""))
            assertEquals("access", live(server).exchangeCode("auth-code", null).accessToken)
            val exchange = server.takeRequest()
            assertEquals("GET", exchange.method)
            assertEquals("authorization_code", exchange.url.queryParameter("grant_type")); assertEquals("auth-code", exchange.url.queryParameter("code"))
            assertEquals(LIVE_ID, exchange.url.queryParameter("client_id"))
            assertEquals("https://login.live.com/oauth20_desktop.srf", exchange.url.queryParameter("redirect_url"))
            assertEquals("service::user.auth.xboxlive.com::MBI_SSL", exchange.url.queryParameter("scope"))
            assertNull(exchange.url.queryParameter("code_verifier"))
            assertEquals("rotated", live(server).refresh("rotated").refreshToken)
            val refresh = server.takeRequest()
            assertEquals("GET", refresh.method); assertEquals("refresh_token", refresh.url.queryParameter("grant_type")); assertEquals("rotated", refresh.url.queryParameter("refresh_token"))
        }
    }
    @Test fun liveChainSendsRawTicketAndSkipsEntitlements() = runBlocking {
        MockWebServer().use { server ->
            server.start(); liveChain(server)
            val session = live(server).minecraft(msa); assertEquals("uuid", session.profile.id)
            val xbox = Kit.json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
            assertEquals("msa-secret", xbox.getValue("Properties").jsonObject.getValue("RpsTicket").jsonPrimitive.content)
            server.takeRequest(); server.takeRequest()
            assertEquals("/profile", server.takeRequest().url.encodedPath)
            assertEquals(4, server.requestCount)
        }
    }
    @Test fun liveProfile404MeansNoMinecraft() = runBlocking {
        MockWebServer().use { server ->
            server.start(); listOf(xbox("x"), xbox("y"), minecraftToken).forEach { server.enqueue(MockResponse(body = it)) }
            server.enqueue(MockResponse(code = 404, body = """{"error":"NOT_FOUND"}"""))
            assertEquals(AccountError.NoMinecraft, assertFailsWith<AccountError> { live(server).minecraft(msa) })
        }
    }
    @Test fun blankProfileIsRejected() = runBlocking {
        MockWebServer().use { server ->
            server.start(); listOf(xbox("x"), xbox("y"), minecraftToken, """{"id":"","name":"Player"}""").forEach { server.enqueue(MockResponse(body = it)) }
            assertEquals(AccountError.InvalidResponse("Profile"), assertFailsWith<AccountError> { live(server).minecraft(msa) })
        }
    }
    @Test fun firstSignInNeedsARefreshToken() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = """{"access_token":"access","expires_in":3600}"""))
            assertEquals(AccountError.InvalidResponse("Microsoft"), assertFailsWith<AccountError> { live(server).signIn("code", null) })
            assertEquals(1, server.requestCount)
        }
    }

    // Errors

    @Test fun xstsCodesAreTyped() = runBlocking {
        assertXboxError(2148916233L, AccountError.NoXboxAccount)
        assertXboxError(2148916235L, AccountError.XboxUnavailableInRegion)
        assertXboxError(2148916236L, AccountError.AdultVerificationRequired)
        assertXboxError(2148916237L, AccountError.AdultVerificationRequired)
        assertXboxError(2148916238L, AccountError.ChildAccount)
        assertXboxError(2148916227L, AccountError.XboxDenied(2148916227L))
    }
    private suspend fun assertXboxError(code: Long, expected: AccountError) {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = xbox("xbox"))); server.enqueue(MockResponse(code = 401, body = """{"XErr":$code}"""))
            assertEquals(expected, assertFailsWith<AccountError> { live(server).minecraft(msa) })
        }
    }
    @Test fun invalidGrantIsRejectionButOutageIsTransient() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse(code = 400, body = """{"error":"invalid_grant","error_description":"refresh-secret expired"}"""))
            server.enqueue(MockResponse(code = 503, body = """{"error":"invalid_grant"}"""))
            server.enqueue(MockResponse(code = 400, body = """{"error":"refresh-secret"}"""))
            server.enqueue(MockResponse(code = 401, body = """{"error":"unauthorized_client"}"""))
            val rejected = assertFailsWith<AccountError.TokenRejected> { live(server).refresh("refresh-secret") }
            assertEquals("invalid_grant", rejected.reason); assertFalse(rejected.toString().contains("secret")); assertFalse(rejected.message.orEmpty().contains("secret"))
            assertEquals(AccountError.Http("Microsoft", 503), assertFailsWith<AccountError> { live(server).refresh("refresh-secret") })
            val unknown = assertFailsWith<AccountError.Http> { client(server).refresh("refresh-secret") } // a code outside the allowlist never leaks
            assertFalse(unknown.toString().contains("secret"))
            assertEquals(AccountError.TokenRejected("unauthorized_client"), assertFailsWith<AccountError> { client(server).refresh("refresh-secret") })
        }
    }
    @Test fun onlyMinecraftLogin403MeansAppNotApproved() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(body = xbox("xbox"))); server.enqueue(MockResponse(body = xbox("xsts"))); server.enqueue(MockResponse(code = 403, body = "secret-do-not-log"))
            assertEquals(AccountError.AppNotApproved, assertFailsWith<AccountError> { client(server).minecraft(msa) })
        }
        MockWebServer().use { server ->
            server.start(); listOf(xbox("x"), xbox("y"), minecraftToken).forEach { server.enqueue(MockResponse(body = it)) }
            server.enqueue(MockResponse(code = 403))
            assertEquals(AccountError.Http("Profile", 403), assertFailsWith<AccountError> { live(server).minecraft(msa) })
        }
    }
    @Test fun providerFailureDoesNotExposeResponseOrTokens() = runBlocking {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse(code = 400, body = "contains-secret"))
            val error = assertFailsWith<AccountError.Http> { client(server).refresh("refresh-secret") }
            assertFalse(error.toString().contains("secret"))
        }
    }

    // Account summaries

    @Test fun accountListAndRemovalPortIosBehavior() {
        val dir = File(root, "accounts"); dir.mkdirs()
        File(dir, "ready.json").writeText("""{"accountId":"ready","username":"Ready","xuid":"1","expiresAt":1800000000}""")
        File(dir, "old.json").writeText("""{"accountId":"old","username":"Old","expiresAt":1600000000}""")
        File(dir, "other.json").writeText("""{"accountId":"other","username":"Other"}""")
        var selected: String? = "old"
        val store = AccountStore(root, { selected }, { selected = it })
        assertEquals("Microsoft", store.list().first { it.id == "old" }.kind) // an expired token still means signed in
        store.remove("old"); assertEquals("other", selected); assertFalse(File(dir, "old.json").exists())
        store.select("missing"); assertEquals("other", selected); store.select("ready"); assertEquals("ready", selected)
        assertNull(store.remove("../outside"))
    }
    @Test fun savedSummariesListBackWithoutTokens() {
        val store = AccountStore(root)
        store.save("0123abcd", "Steve", microsoft = true, expiresAt = 1_800_000_000_000)
        store.save("dev-offline", "Dev", microsoft = false)
        assertEquals(listOf("Dev" to "Offline", "Steve" to "Microsoft"), store.list().map { it.name to it.kind })
        store.save("0123abcd", "Alex", microsoft = true)
        assertEquals("Alex", store.list().single { it.id == "0123abcd" }.name)
        assertEquals(setOf("0123abcd.json", "dev-offline.json"), File(root, "accounts").list()!!.toSet())
    }

    private companion object {
        /** A made-up 16-hex Live ID: never a real client ID in source. */
        const val LIVE_ID = "00000000abcd1234"
    }
}
