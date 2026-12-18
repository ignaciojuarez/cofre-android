package com.ignacio.cofre.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ignacio.cofre.BuildConfig
import com.ignacio.cofre.R
import com.ignacio.cofre.accounts.Accounts
import com.ignacio.cofre.design.Badge
import com.ignacio.cofre.design.Banner
import com.ignacio.cofre.design.BlockButton
import com.ignacio.cofre.design.BlockRow
import com.ignacio.cofre.design.ButtonRole
import com.ignacio.cofre.design.ButtonSize
import com.ignacio.cofre.design.ListSection
import com.ignacio.cofre.design.PixelGlyph
import com.ignacio.cofre.design.PixelIcon
import com.ignacio.cofre.design.Spinner
import com.ignacio.cofre.design.Tone
import com.ignacio.cofre.ui.common.ConfirmSheet

/** The account list, Microsoft sign-in, and (debug builds) the offline Dev account. Used in Settings. */
@Composable
fun AccountsPanel(
    accounts: Accounts,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedId = accounts.selected?.account?.id
    val canSignIn = accounts.configured && !accounts.busy
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!accounts.configured) {
            Banner(stringResource(R.string.signin_not_configured), PixelGlyph.Key, Modifier.testTag("signin.notConfigured"), tone = Tone.Warn)
        }
        SignInStatus(accounts)
        if (accounts.entries.isNotEmpty()) {
            ListSection {
                accounts.entries.forEach { entry ->
                    AccountRow(
                        entry,
                        active = entry.account.id == selectedId,
                        signInEnabled = canSignIn,
                        onSelect = { accounts.select(entry.account.id) },
                        onSignIn = { accounts.begin(context, reauthAccountId = entry.account.id) },
                        onRemove = { removing = entry.account.id },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // First account: plain sign-in. Another: Microsoft's account picker, so it doesn't reuse the last one.
            val first = accounts.entries.isEmpty()
            BlockButton(
                stringResource(if (first) R.string.accounts_sign_in else R.string.accounts_add),
                { accounts.begin(context, promptSelectAccount = !first) },
                Modifier.weight(1f).testTag("accounts.signIn"),
                role = if (first) ButtonRole.Primary else ButtonRole.Secondary,
                icon = PixelGlyph.Head,
                enabled = canSignIn,
                loading = accounts.busy,
            )
            if (BuildConfig.DEBUG && accounts.entries.none { it.offline }) {
                BlockButton(stringResource(R.string.accounts_dev), accounts::addDevAccount, Modifier.weight(1f).testTag("accounts.dev"))
            }
        }
    }
    removing?.let { id ->
        val name = accounts.entries.firstOrNull { it.account.id == id }?.account?.name.orEmpty()
        ConfirmSheet(
            stringResource(R.string.accounts_remove_title, name),
            stringResource(R.string.accounts_remove_body),
            stringResource(R.string.remove),
            onConfirm = { accounts.remove(id) },
            onDismiss = { removing = null },
        )
    }
}

/** The sign-in in progress, its error (with Try again) or its result. [showDone] off hides a plain success. */
@Composable
fun SignInStatus(
    accounts: Accounts,
    modifier: Modifier = Modifier,
    showDone: Boolean = true,
) {
    val context = LocalContext.current
    when (val state = accounts.signIn) {
        is Accounts.SignIn.Failed -> Banner(state.message, PixelGlyph.Cross, modifier.testTag("signin.error"), tone = Tone.Danger) {
            if (state.canRetry) BlockButton(stringResource(R.string.signin_retry), { accounts.retry(context) }, Modifier.testTag("signin.retry"), size = ButtonSize.Small)
            BlockButton(stringResource(R.string.dismiss), accounts::dismissError, size = ButtonSize.Small)
        }
        is Accounts.SignIn.Done -> when {
            state.notice != null -> Banner(state.notice, PixelGlyph.Head, modifier.testTag("signin.notice"), tone = Tone.Warn) {
                BlockButton(stringResource(R.string.dismiss), accounts::dismissError, size = ButtonSize.Small)
            }
            showDone -> Banner(stringResource(R.string.signin_done, state.name), PixelGlyph.Check, modifier.testTag("signin.done"), tone = Tone.Success) {
                BlockButton(stringResource(R.string.dismiss), accounts::dismissError, size = ButtonSize.Small)
            }
        }
        Accounts.SignIn.Working -> BlockRow(stringResource(R.string.signin_working), modifier, leading = { Spinner() })
        Accounts.SignIn.Waiting -> BlockRow(stringResource(R.string.signin_waiting), modifier, leading = { Spinner() })
        Accounts.SignIn.Idle -> Unit
    }
}

@Composable
private fun AccountRow(
    entry: Accounts.Entry,
    active: Boolean,
    signInEnabled: Boolean,
    onSelect: () -> Unit,
    onSignIn: () -> Unit,
    onRemove: () -> Unit,
) {
    val account = entry.account
    BlockRow(
        account.name,
        subtitle = when {
            entry.signedOut -> stringResource(R.string.accounts_signed_out)
            entry.offline -> stringResource(R.string.accounts_offline)
            else -> stringResource(R.string.accounts_microsoft)
        },
        selected = active,
        onClick = onSelect,
        leading = { PixelIcon(PixelGlyph.Head, size = 22.dp) },
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (active && !entry.signedOut) Badge(stringResource(R.string.accounts_active), tone = Tone.Success)
                if (entry.signedOut) {
                    BlockButton(
                        stringResource(R.string.accounts_sign_in_again), onSignIn, Modifier.testTag("accounts.signInAgain"),
                        role = ButtonRole.Primary, size = ButtonSize.Small, enabled = signInEnabled,
                    )
                }
                BlockButton(stringResource(R.string.remove), onRemove, role = ButtonRole.GhostDanger, size = ButtonSize.Small)
            }
        },
    )
}
