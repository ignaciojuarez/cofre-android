package com.ignacio.cofre.accounts

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.ignacio.cofre.CofreApp
import com.ignacio.cofre.MainActivity

/**
 * Receives Microsoft's redirect (`ms-xal-<id>://auth` or `cofre://auth`), hands it to [Accounts], and returns to
 * Cofre. Only a VIEW of this build's redirect brings Cofre forward; anything else just closes.
 */
class AuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val accounts = (application as CofreApp).graph.accounts
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
        if (uri != null && accounts.isCallback(uri)) {
            accounts.complete(uri)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
