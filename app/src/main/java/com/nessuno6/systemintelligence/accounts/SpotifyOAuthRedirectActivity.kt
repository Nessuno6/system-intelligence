package com.nessuno6.systemintelligence.accounts

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nessuno6.systemintelligence.MainActivity
import com.nessuno6.systemintelligence.provider.IndexedFilesProvider
import kotlinx.coroutines.launch

/**
 * Receives Spotify OAuth 2.0 PKCE redirects (`si-media://callback/spotify`),
 * exchanges the authorization code for hardware-encrypted tokens inside System Intelligence,
 * and returns directly to Settings → Connected accounts.
 */
class SpotifyOAuthRedirectActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callbackUri = intent?.data
        if (callbackUri == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            val res = ConnectedAccountsManager.handleSpotifyRedirect(applicationContext, callbackUri)
            val msg = res.getOrElse { it.message ?: "Spotify sign-in failed" }
            Toast.makeText(this@SpotifyOAuthRedirectActivity, msg, Toast.LENGTH_LONG).show()
            val openIntent = Intent(this@SpotifyOAuthRedirectActivity, MainActivity::class.java).apply {
                action = IndexedFilesProvider.ACTION_OPEN_AI_SETTINGS
                putExtra("section", "accounts")
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(openIntent)
            finish()
        }
    }
}
