package com.ignacio.cofre.kit.accounts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ignacio.cofre.kit.common.Kit
import com.ignacio.cofre.kit.common.await
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** RFC 7636, using only APIs available on Android 28. */
class Pkce(val verifier: String = random()) {
    init { require(verifier.matches(Regex("[A-Za-z0-9._~-]{43,128}"))) }
    val challenge: String get() = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    override fun toString(): String = "Pkce(redacted)"
    companion object {
        fun random(): String { val bytes = ByteArray(32); SecureRandom().nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) }
    }
}

/**
 * Which Microsoft OAuth flow a client ID uses.
 * - [LiveXal]: a 16-hex Live ID (Xbox/Mojang titles, as Cofre iOS uses). MBI_SSL scope, desktop redirect that Microsoft
 *   forwards to `ms-xal-<id>://auth`, token calls as GET, a raw RpsTicket, no PKCE.
 * - [EntraPkce]: an Azure app GUID. PKCE S256, `XboxLive.signin offline_access`, `cofre://auth`, `d=` RpsTicket.
 */
enum class AuthMode {
    LiveXal, EntraPkce;

    companion object {
        private val LIVE_ID = Regex("[0-9a-fA-F]{16}")
        fun forClientId(clientId: String): AuthMode = if (LIVE_ID.matches(clientId)) LiveXal else EntraPkce

        /** Where the browser hands the code back to the app. Must match the manifest (app/build.gradle.kts). */
        fun callbackUri(clientId: String): String =
            if (forClientId(clientId) == LiveXal) "ms-xal-${clientId.lowercase()}://auth" else "cofre://auth"
    }
}

sealed class AccountError(message: String) : Exception(message) {
    data object NoXboxAccount : AccountError("Create an Xbox account first")
    data object XboxUnavailableInRegion : AccountError("Xbox Live isn't available in this account's country")
    data object AdultVerificationRequired : AccountError("The Xbox account needs adult verification")
    data object ChildAccount : AccountError("The Xbox child account needs family approval")
    data object NoMinecraft : AccountError("This account does not own Minecraft Java")
    data object AppNotApproved : AccountError("The client application is not approved for Minecraft")
    data class XboxDenied(val code: Long?) : AccountError("Xbox authorization denied")
    /** Microsoft refused the code or refresh token itself ([reason] is an allowlisted OAuth error code): sign in again. */
    data class TokenRejected(val reason: String) : AccountError("Microsoft rejected the sign-in ($reason)")
    /** Transient: busy, down, or an unexpected status. Keep the refresh token and try again later. */
    data class Http(val stage: String, val status: Int) : AccountError("$stage failed (HTTP $status)")
    data class InvalidResponse(val stage: String) : AccountError("Invalid $stage response")
}

/**
 * Microsoft → Xbox Live → XSTS → Minecraft services, without a client secret. Consumer accounts only: work/school
 * tenants cannot own Minecraft Java. The caller validates the OAuth callback (state, scheme) before passing the code.
 * Secrets are returned to the caller for platform secure storage; this class never persists/logs them.
 */
class MinecraftAccounts(
    private val clientId: String,
    private val redirectUri: String = AuthMode.callbackUri(clientId),
    private val http: OkHttpClient = Kit.http,
    private val endpoints: Endpoints = Endpoints(),
) {
    init { require(clientId.isNotBlank() && redirectUri.isNotBlank()) }
    val mode: AuthMode = AuthMode.forClientId(clientId)

    data class Endpoints(
        val authorize: String = "https://login.live.com/oauth20_authorize.srf",
        val token: String = "https://login.live.com/oauth20_token.srf",
        val xbox: String = "https://user.auth.xboxlive.com/user/authenticate",
        val xsts: String = "https://xsts.auth.xboxlive.com/xsts/authorize",
        val minecraft: String = "https://api.minecraftservices.com/authentication/login_with_xbox",
        val entitlements: String = "https://api.minecraftservices.com/entitlements/mcstore",
        val profile: String = "https://api.minecraftservices.com/minecraft/profile",
    )
    @Serializable data class MsaToken(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long,
        @SerialName("token_type") val tokenType: String = "Bearer",
        val scope: String? = null,
    ) { override fun toString(): String = "MsaToken(redacted)" }
    @Serializable data class MinecraftToken(
        @SerialName("access_token") val accessToken: String,
        @SerialName("expires_in") val expiresIn: Long,
        @SerialName("token_type") val tokenType: String = "Bearer",
    ) { override fun toString(): String = "MinecraftToken(redacted)" }
    @Serializable data class Profile(val id: String, val name: String, val skins: List<JsonObject> = emptyList(), val capes: List<JsonObject> = emptyList()) {
        override fun toString(): String = "Profile(redacted)"
    }
    data class Session(val msa: MsaToken, val minecraft: MinecraftToken, val profile: Profile) {
        override fun toString(): String = "Session(redacted)"
    }
    @Serializable private data class XboxToken(@SerialName("Token") val token: String, @SerialName("DisplayClaims") val claims: Claims) {
        @Serializable data class Claims(val xui: List<User>)
        @Serializable data class User(val uhs: String)
        override fun toString(): String = "XboxToken(redacted)"
    }

    /**
     * The browser sign-in page. [pkce] is required for [AuthMode.EntraPkce] and unused by [AuthMode.LiveXal].
     * [selectAccount] asks Microsoft for its account picker (adding a second account).
     */
    fun authorizeUrl(state: String, pkce: Pkce?, selectAccount: Boolean = false): HttpUrl {
        require(state.isNotBlank())
        val url = endpoints.authorize.toHttpUrl().newBuilder().addQueryParameter("client_id", clientId).addQueryParameter("response_type", "code")
        when (mode) {
            AuthMode.LiveXal -> url.addQueryParameter("scope", LIVE_SCOPE).addQueryParameter("redirect_url", LIVE_REDIRECT)
            AuthMode.EntraPkce -> url.addQueryParameter("redirect_uri", redirectUri).addQueryParameter("scope", SCOPE)
                .addQueryParameter("code_challenge", requireNotNull(pkce).challenge).addQueryParameter("code_challenge_method", "S256")
        }
        url.addQueryParameter("state", state)
        if (selectAccount) url.addQueryParameter("prompt", "select_account")
        return url.build()
    }

    suspend fun exchangeCode(code: String, pkce: Pkce?): MsaToken {
        require(code.isNotBlank())
        return token("authorization_code", "code", code, pkce)
    }

    /** Renews the Microsoft token; a token response without a new refresh token keeps [refreshToken]. */
    suspend fun refresh(refreshToken: String): MsaToken {
        require(refreshToken.isNotBlank())
        val token = token("refresh_token", "refresh_token", refreshToken, null)
        return if (token.refreshToken.isNullOrBlank()) token.copy(refreshToken = refreshToken) else token
    }

    /** First sign-in: the account is only usable later with a refresh token, so one is required. */
    suspend fun signIn(code: String, pkce: Pkce?): Session {
        val msa = exchangeCode(code, pkce)
        if (msa.refreshToken.isNullOrBlank()) throw AccountError.InvalidResponse("Microsoft")
        return minecraft(msa)
    }

    suspend fun minecraft(msa: MsaToken): Session {
        // MBI_SSL tickets go to Xbox as they are; XboxLive.signin tickets need the "d=" prefix.
        val ticket = if (mode == AuthMode.LiveXal) msa.accessToken else "d=${msa.accessToken}"
        val xbox = decode<XboxToken>("Xbox", request("Xbox", endpoints.xbox, jsonBody(buildJsonObject {
            put("Properties", buildJsonObject { put("AuthMethod", "RPS"); put("SiteName", "user.auth.xboxlive.com"); put("RpsTicket", ticket) })
            put("RelyingParty", "http://auth.xboxlive.com"); put("TokenType", "JWT")
        })))
        val xsts = decode<XboxToken>("XSTS", request("XSTS", endpoints.xsts, jsonBody(buildJsonObject {
            put("Properties", buildJsonObject { put("SandboxId", "RETAIL"); put("UserTokens", JsonArray(listOf(JsonPrimitive(xbox.token)))) })
            put("RelyingParty", "rp://api.minecraftservices.com/"); put("TokenType", "JWT")
        })))
        val uhs = xsts.claims.xui.firstOrNull()?.uhs?.takeIf { it.isNotBlank() } ?: throw AccountError.InvalidResponse("XSTS")
        val minecraft = decode<MinecraftToken>("Minecraft", request("Minecraft", endpoints.minecraft, jsonBody(buildJsonObject {
            put("identityToken", "XBL3.0 x=$uhs;${xsts.token}")
        })))
        if (minecraft.accessToken.isBlank()) throw AccountError.InvalidResponse("Minecraft")
        // Like Cofre iOS, LiveXal trusts the profile (404 = no game): Game Pass entitlements don't always list the game.
        if (mode == AuthMode.EntraPkce) {
            val entitlements = decode<JsonObject>("Entitlements", request("Entitlements", endpoints.entitlements, bearer = minecraft.accessToken))
            val items = entitlements["items"] as? JsonArray ?: throw AccountError.InvalidResponse("Entitlements")
            if (items.none { (it as? JsonObject)?.get("name")?.jsonPrimitive?.content in setOf("game_minecraft", "product_minecraft") }) throw AccountError.NoMinecraft
        }
        val profile = decode<Profile>("Profile", request("Profile", endpoints.profile, bearer = minecraft.accessToken))
        if (profile.id.isBlank() || profile.name.isBlank()) throw AccountError.InvalidResponse("Profile")
        return Session(msa, minecraft, profile)
    }

    private suspend fun token(grant: String, field: String, value: String, pkce: Pkce?): MsaToken {
        val text = when (mode) {
            // Live's desktop flow takes the token request as a GET, exactly like Cofre iOS (MicrosoftAuthenticator.m).
            AuthMode.LiveXal -> request("Microsoft", endpoints.token.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", clientId).addQueryParameter(field, value).addQueryParameter("grant_type", grant)
                .addQueryParameter("redirect_url", LIVE_REDIRECT).addQueryParameter("scope", LIVE_SCOPE).build().toString())
            AuthMode.EntraPkce -> {
                val form = FormBody.Builder().add("client_id", clientId).add("redirect_uri", redirectUri).add("scope", SCOPE)
                    .add("grant_type", grant).add(field, value)
                if (grant == "authorization_code") form.add("code_verifier", requireNotNull(pkce).verifier)
                request("Microsoft", endpoints.token, form.build())
            }
        }
        val token = decode<MsaToken>("Microsoft", text)
        if (token.accessToken.isBlank()) throw AccountError.InvalidResponse("Microsoft")
        return token
    }

    private inline fun <reified T> decode(stage: String, text: String): T = try {
        Kit.json.decodeFromString<T>(text)
    } catch (_: IllegalArgumentException) { throw AccountError.InvalidResponse(stage) }
    private fun jsonBody(value: JsonObject): RequestBody = Kit.json.encodeToString(value).toRequestBody("application/json".toMediaType())
    private suspend fun request(stage: String, url: String, body: RequestBody? = null, bearer: String? = null): String {
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            if (body != null) post(body)
            if (bearer != null) header("Authorization", "Bearer $bearer")
        }.build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).await().use {
                val text = it.body.string()
                // Never put provider response bodies (which may contain credentials) in exceptions.
                if (!it.isSuccessful) throw failure(stage, it.code, text)
                text
            }
        }
    }

    internal companion object {
        const val SCOPE = "XboxLive.signin offline_access"
        const val LIVE_SCOPE = "service::user.auth.xboxlive.com::MBI_SSL"
        const val LIVE_REDIRECT = "https://login.live.com/oauth20_desktop.srf"
        /** OAuth errors that mean the grant itself is dead. Only these codes ever leave the response body. */
        private val REJECTED = setOf("invalid_grant", "unauthorized_client", "invalid_client")

        fun failure(stage: String, status: Int, body: String): AccountError {
            val json = runCatching { Kit.json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            when (stage) {
                "Microsoft" -> if (status == 400 || status == 401) {
                    val code = (json?.get("error") as? JsonPrimitive)?.contentOrNull
                    if (code != null && code in REJECTED) return AccountError.TokenRejected(code)
                }
                "Xbox", "XSTS" -> when (val code = (json?.get("XErr") as? JsonPrimitive)?.longOrNull) {
                    null -> Unit
                    2148916233L -> return AccountError.NoXboxAccount
                    2148916235L -> return AccountError.XboxUnavailableInRegion
                    2148916236L, 2148916237L -> return AccountError.AdultVerificationRequired
                    2148916238L -> return AccountError.ChildAccount
                    else -> return AccountError.XboxDenied(code)
                }
                // Only login_with_xbox answers 403 for an app Mojang hasn't approved.
                "Minecraft" -> if (status == 403) return AccountError.AppNotApproved
                "Profile" -> if (status == 404) return AccountError.NoMinecraft
            }
            return AccountError.Http(stage, status)
        }
    }
}
