package com.ignacio.cofre.accounts

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.ignacio.cofre.AppGraph
import com.ignacio.cofre.BuildConfig
import com.ignacio.cofre.R
import com.ignacio.cofre.kit.accounts.AccountError
import com.ignacio.cofre.kit.accounts.AccountStore
import com.ignacio.cofre.kit.accounts.AuthMode
import com.ignacio.cofre.kit.accounts.MinecraftAccounts
import com.ignacio.cofre.kit.accounts.Pkce
import com.ignacio.cofre.kit.common.Kit
import com.ignacio.cofre.message
import com.ignacio.cofre.onIo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Minecraft accounts: Microsoft sign-in in the browser, the account list, and the session a launch needs. Summaries
 * (name, id) sit in plain JSON for [AccountStore]; every token and the pending sign-in sit in the [AppGraph.vault].
 * The flow (Live XAL or Entra PKCE) follows the build's client ID: see [AuthMode].
 */
class Accounts(
    private val graph: AppGraph,
    private val endpoints: MinecraftAccounts.Endpoints = MinecraftAccounts.Endpoints(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val store = AccountStore(
        graph.home,
        readSelected = { graph.settings.value.selectedAccount },
        writeSelected = { id -> graph.settings.update { it.copy(selectedAccount = id) } },
    )

    /** An account row: [signedOut] when its Microsoft refresh token is gone, so it needs signing in again. */
    data class Entry(val account: AccountStore.Account, val signedOut: Boolean) {
        val offline: Boolean get() = account.kind == "Offline"
    }

    sealed interface SignIn {
        data object Idle : SignIn
        /** The browser is open; the redirect brings the code back. */
        data object Waiting : SignIn
        data object Working : SignIn
        data class Failed(val message: String, val canRetry: Boolean = true) : SignIn
        /** Signed in as [name]. A [notice] means it didn't go as asked (another account than the one re-signed). */
        data class Done(val name: String, val notice: String? = null) : SignIn
    }

    /** What a launch passes to the game. */
    data class Session(val name: String, val uuid: String, val accessToken: String, val offline: Boolean) {
        override fun toString(): String = "Session(redacted)"
    }

    /** The one sign-in in flight, kept encrypted so it survives Android stopping Cofre while the browser is open. */
    @Serializable
    internal data class Pending(val state: String, val verifier: String? = null, val createdAtMs: Long, val reauthId: String? = null) {
        override fun toString(): String = "Pending(redacted)"
    }

    var entries by mutableStateOf<List<Entry>>(emptyList())
        private set
    var signIn by mutableStateOf<SignIn>(SignIn.Idle)
        private set

    /** False when this build has no Microsoft client ID: the UI says so instead of failing. */
    val configured: Boolean get() = graph.microsoftClientId.isNotBlank()

    /** A sign-in is open in the browser or finishing: the sign-in buttons wait. */
    val busy: Boolean get() = signIn == SignIn.Waiting || signIn == SignIn.Working

    /**
     * The account a launch uses: the chosen one while it can play, else the first that can (a Microsoft one before
     * the debug Dev account), else the chosen one so the UI can ask to sign it in again.
     */
    val selected: Entry?
        get() {
            val chosen = entries.firstOrNull { it.account.active }
            if (chosen != null && !chosen.signedOut) return chosen
            return entries.firstOrNull { !it.signedOut && !it.offline } ?: entries.firstOrNull { !it.signedOut } ?: chosen ?: entries.firstOrNull()
        }

    /** The selected account can play. */
    val ready: Boolean get() = selected?.signedOut == false

    /** Where Microsoft sends the browser back: `ms-xal-<id>://auth` (Live XAL) or `cofre://auth` (Entra). */
    val callbackUri: String get() = AuthMode.callbackUri(graph.microsoftClientId)

    private val client: MinecraftAccounts by lazy { MinecraftAccounts(graph.microsoftClientId, callbackUri, endpoints = endpoints) }
    private val locks = ConcurrentHashMap<String, Mutex>()
    private var lastRequest: Pair<Boolean, String?> = false to null

    init {
        refresh()
    }

    /** Reloads the account list. */
    fun refresh() {
        entries = runCatching { store.list() }.getOrDefault(emptyList())
            .filter { BuildConfig.DEBUG || it.kind != "Offline" }
            .map { Entry(it, it.kind == "Microsoft" && graph.vault.get(refreshKey(it.id)) == null) }
    }

    /**
     * Back in Cofre. Still [SignIn.Waiting] means the browser closed without a redirect (a real one already moved on
     * to Working). The pending sign-in stays, so a redirect that arrives late still completes.
     */
    fun onResume() {
        if (signIn == SignIn.Waiting) signIn = SignIn.Idle
        refresh()
    }

    /**
     * Opens Microsoft's sign-in page, once at a time. [promptSelectAccount] shows Microsoft's account picker (adding
     * another account); [reauthAccountId] is the row being signed in again, which must come back as the same player.
     */
    fun begin(context: Context, promptSelectAccount: Boolean = false, reauthAccountId: String? = null) {
        if (busy) return
        if (!configured) {
            signIn = SignIn.Failed(context.getString(R.string.signin_not_configured), canRetry = false)
            return
        }
        lastRequest = promptSelectAccount to reauthAccountId
        val pkce = if (client.mode == AuthMode.EntraPkce) Pkce() else null
        val pending = Pending(UUID.randomUUID().toString(), pkce?.verifier, now(), reauthAccountId)
        try {
            graph.vault.setAll(mapOf(PENDING to Kit.json.encodeToString(pending), LEGACY_VERIFIER to null, LEGACY_STATE to null))
        } catch (e: Exception) {
            signIn = SignIn.Failed(context.message(e))
            return
        }
        signIn = SignIn.Waiting
        if (!openBrowser(context, client.authorizeUrl(pending.state, pkce, promptSelectAccount).toString().toUri())) {
            runCatching { graph.vault.set(PENDING, null) }
            signIn = SignIn.Failed(context.getString(R.string.signin_no_browser), canRetry = false)
        }
    }

    /** Begins again with the last request's options, after a failure. */
    fun retry(context: Context) {
        if (signIn is SignIn.Failed) signIn = SignIn.Idle
        begin(context, lastRequest.first, lastRequest.second)
    }

    /** [uri] is this build's sign-in redirect (the scheme and host the manifest routes here). */
    fun isCallback(uri: Uri): Boolean {
        val expected = callbackUri.toUri()
        return configured && uri.scheme.equals(expected.scheme, ignoreCase = true) && uri.host == expected.host
    }

    /**
     * The redirect. Only one for the pending sign-in counts: its state must match when the redirect carries one
     * (Entra always does; Microsoft echoes it on errors too). A Live XAL redirect without state counts only on its own
     * `ms-xal-<id>://auth` scheme while a sign-in is pending. Anything else is ignored, so it can't cancel a sign-in.
     * Returns whether the redirect was taken.
     */
    fun complete(uri: Uri): Boolean {
        if (!isCallback(uri) || signIn == SignIn.Working) return false
        val pending = readPending() ?: return false
        val state = uri.getQueryParameter("state")
        if (state != null && state != pending.state) return false
        if (state == null && client.mode != AuthMode.LiveXal) return false
        // Consume once: a second copy of the same redirect finds nothing.
        if (runCatching { graph.vault.take(PENDING) }.getOrNull()?.let(::decodePending)?.state != pending.state) return false
        val code = uri.getQueryParameter("code")
        when {
            now() - pending.createdAtMs > PENDING_TTL_MS -> signIn = SignIn.Failed(graph.context.getString(R.string.signin_expired))
            uri.getQueryParameter("error") != null || code.isNullOrBlank() -> signIn = SignIn.Failed(graph.context.getString(R.string.signin_cancelled))
            client.mode == AuthMode.EntraPkce && pending.verifier == null -> signIn = SignIn.Failed(graph.context.getString(R.string.signin_state_mismatch))
            else -> finish(code, pending)
        }
        return true
    }

    private fun finish(code: String, pending: Pending) {
        signIn = SignIn.Working
        graph.scope.launch {
            signIn = try {
                val session = client.signIn(code, pending.verifier?.let(::Pkce))
                val profile = session.profile
                if (pending.reauthId != null && pending.reauthId != profile.id) {
                    // Another Microsoft account came back: its tokens are dropped and the row keeps waiting for its own.
                    SignIn.Done(profile.name, graph.context.getString(R.string.signin_other_account, profile.name))
                } else {
                    lock(profile.id).withLock { graph.onIo { save(session) } }
                    store.select(profile.id)
                    SignIn.Done(profile.name)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SignIn.Failed(describe(e))
            }
            refresh()
        }
    }

    fun dismissError() {
        if (signIn is SignIn.Failed || signIn is SignIn.Done) signIn = SignIn.Idle
    }

    fun select(id: String) {
        store.select(id)
        refresh()
    }

    fun remove(id: String) {
        store.remove(id)
        graph.vault.removeAll("account.$id.")
        refresh()
    }

    /** Debug builds only: an offline "Dev" account to exercise the launch pipeline without Microsoft. */
    fun addDevAccount() {
        check(BuildConfig.DEBUG)
        store.save(DEV_ID, "Dev", microsoft = false)
        graph.settings.update { it.copy(selectedAccount = DEV_ID) }
        refresh()
    }

    /** The selected account's game session, refreshing its Minecraft token when it has expired. */
    suspend fun session(): Session {
        val entry = selected ?: error(graph.context.getString(R.string.play_need_account))
        val id = entry.account.id
        if (entry.offline) return Session(entry.account.name, offlineUuid(entry.account.name), "0", offline = true)
        return lock(id).withLock {
            val (token, expires, refreshToken) = graph.onIo { Triple(graph.vault.get(accessKey(id)), graph.vault.get(expiryKey(id))?.toLongOrNull() ?: 0, graph.vault.get(refreshKey(id))) }
            if (token != null && expires > now() + 60_000) return@withLock Session(entry.account.name, id, token, offline = false)
            refreshToken ?: error(graph.context.getString(R.string.accounts_signed_out))
            val session = try {
                val msa = client.refresh(refreshToken)
                // Kept at once: Microsoft may have rotated it, and a later Xbox or Minecraft failure mustn't lose it.
                if (msa.refreshToken != refreshToken) graph.onIo { graph.vault.set(refreshKey(id), msa.refreshToken) }
                client.minecraft(msa)
            } catch (e: AccountError) {
                if (!refreshRejected(e)) throw IllegalStateException(describe(e), e)
                graph.onIo { graph.vault.set(refreshKey(id), null) }
                refresh()
                throw IllegalStateException(graph.context.getString(R.string.accounts_signed_out), e)
            }
            if (session.profile.id != id) throw IllegalStateException(describe(AccountError.InvalidResponse("Profile")))
            graph.onIo { save(session) }
            Session(session.profile.name, session.profile.id, session.minecraft.accessToken, offline = false)
        }
    }

    /** A sentence for [e]: what went wrong and what to do, never a provider response or token. */
    fun describe(e: Throwable): String {
        val c = graph.context
        return when (e) {
            AccountError.NoXboxAccount -> c.getString(R.string.signin_error_no_xbox)
            AccountError.XboxUnavailableInRegion -> c.getString(R.string.signin_error_region)
            AccountError.AdultVerificationRequired -> c.getString(R.string.signin_error_adult)
            AccountError.ChildAccount -> c.getString(R.string.signin_error_child)
            AccountError.NoMinecraft -> c.getString(R.string.signin_error_no_minecraft)
            AccountError.AppNotApproved -> c.getString(R.string.signin_error_app)
            is AccountError.XboxDenied -> c.getString(R.string.signin_error_xbox, e.code?.toString() ?: "?")
            is AccountError.TokenRejected -> c.getString(R.string.signin_error_rejected)
            is AccountError.Http -> c.getString(R.string.signin_error_network, "${e.stage} ${e.status}")
            is AccountError.InvalidResponse -> c.getString(R.string.signin_error_invalid)
            is java.io.IOException -> c.getString(R.string.signin_error_offline)
            else -> c.message(e)
        }
    }

    private fun readPending(): Pending? = graph.vault.get(PENDING)?.let(::decodePending)

    private fun decodePending(text: String): Pending? = runCatching { Kit.json.decodeFromString<Pending>(text) }.getOrNull()

    private fun lock(id: String): Mutex = locks.getOrPut(id) { Mutex() }

    /** Summary first, then every token in one vault write, so a crash never leaves half a sign-in. */
    private fun save(session: MinecraftAccounts.Session) {
        val id = session.profile.id
        val expiresAt = now() + session.minecraft.expiresIn * 1000
        store.save(id, session.profile.name, microsoft = true, expiresAt = expiresAt)
        graph.vault.setAll(
            buildMap {
                put(accessKey(id), session.minecraft.accessToken)
                put(expiryKey(id), expiresAt.toString())
                session.msa.refreshToken?.takeIf { it.isNotBlank() }?.let { put(refreshKey(id), it) }
            },
        )
    }

    internal companion object {
        /** Microsoft refused the refresh token itself (`invalid_grant` and friends): sign in again. */
        fun refreshRejected(e: AccountError): Boolean = e is AccountError.TokenRejected

        /**
         * The sign-in page in a Custom Tab, else any browser. Never ephemeral: Microsoft's security prompts and
         * passkeys need the browser's own session (as on iOS). False when nothing can open it.
         */
        fun openBrowser(context: Context, uri: Uri): Boolean {
            val newTask = context !is Activity
            try {
                val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
                if (newTask) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                tab.launchUrl(context, uri)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
            return try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).apply { if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        const val PENDING = "signin.pending"
        const val PENDING_TTL_MS = 15 * 60_000L
        private const val LEGACY_VERIFIER = "signin.verifier"
        private const val LEGACY_STATE = "signin.state"
        const val DEV_ID = "dev-offline"
        fun refreshKey(id: String) = "account.$id.refresh"
        fun accessKey(id: String) = "account.$id.access"
        fun expiryKey(id: String) = "account.$id.expiry"

        /** Minecraft's offline UUID: a name-based (v3) UUID of "OfflinePlayer:<name>". */
        fun offlineUuid(name: String): String =
            UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray()).toString().replace("-", "")
    }
}
