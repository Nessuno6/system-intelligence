package com.nessuno6.systemintelligence.accounts

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.nessuno6.systemintelligence.data.IndexDatabase
import com.nessuno6.systemintelligence.data.IndexedType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed class YouTubeAuthOutcome {
    data class Authorized(val accessToken: String) : YouTubeAuthOutcome()
    data class NeedsConsent(val pendingIntent: PendingIntent) : YouTubeAuthOutcome()
    data class Error(val message: String) : YouTubeAuthOutcome()
}

data class ConnectedYouTubeChannel(
    val channelId: String,
    val title: String,
    val handle: String = "",
    val fromOAuth: Boolean = false,
)

data class ConnectedAccountsSnapshot(
    val spotifyClientId: String = "",
    val spotifySignedIn: Boolean = false,
    val spotifyDisplayName: String = "",
    val spotifyFavoriteArtists: List<String> = emptyList(),
    val spotifyFavoritePlaylists: List<String> = emptyList(),
    val youtubeSignedIn: Boolean = false,
    val youtubeChannelTitle: String = "",
    val youtubeChannels: List<ConnectedYouTubeChannel> = emptyList(),
) {
    val spotifyPersonalized: Boolean
        get() = spotifySignedIn || spotifyFavoriteArtists.isNotEmpty() || spotifyFavoritePlaylists.isNotEmpty()

    val youtubePersonalized: Boolean
        get() = youtubeSignedIn || youtubeChannels.isNotEmpty()

    fun spotifyStatus(): String = when {
        spotifySignedIn && spotifyDisplayName.isNotBlank() -> "Signed in as $spotifyDisplayName"
        spotifySignedIn -> "Signed in via Spotify"
        spotifyFavoriteArtists.isNotEmpty() || spotifyFavoritePlaylists.isNotEmpty() -> {
            val n = spotifyFavoriteArtists.size + spotifyFavoritePlaylists.size
            "$n saved taste ${if (n == 1) "item" else "items"}"
        }
        else -> "Not connected"
    }

    fun youtubeStatus(): String = when {
        youtubeSignedIn && youtubeChannelTitle.isNotBlank() -> "Signed in as $youtubeChannelTitle · ${youtubeChannels.size} channels"
        youtubeSignedIn -> "Signed in · ${youtubeChannels.size} channels"
        youtubeChannels.isNotEmpty() -> "${youtubeChannels.size} ${if (youtubeChannels.size == 1) "channel" else "channels"} followed"
        else -> "Not connected"
    }

    fun settingsSummary(): String {
        val parts = mutableListOf<String>()
        if (spotifySignedIn) parts += "Spotify signed in"
        else if (spotifyPersonalized) parts += "Spotify taste"
        if (youtubeSignedIn) parts += "YouTube signed in"
        else if (youtubeChannels.isNotEmpty()) parts += "YouTube (${youtubeChannels.size} ch)"
        return if (parts.isEmpty()) "Spotify & YouTube · Not connected" else parts.joinToString(" · ")
    }
}

data class PersonalizedSpotifyPick(
    val title: String,
    val artist: String,
    val mood: String,
    val thumbnailUrl: String = "",
    val reason: String,
    val spotifyUri: String,
    val spotifyWebUrl: String,
    val sourceLabel: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("artist", artist)
        put("mood", mood)
        put("thumbnail_url", thumbnailUrl)
        put("reason", reason)
        put("spotify_uri", spotifyUri)
        put("spotify_web_url", spotifyWebUrl)
        put("source_label", sourceLabel)
    }
}

data class PersonalizedYouTubePick(
    val title: String,
    val channel: String,
    val videoId: String,
    val videoUrl: String,
    val thumbnailUrl: String,
    val publishedAt: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("channel", channel)
        put("video_id", videoId)
        put("video_url", videoUrl)
        put("thumbnail_url", thumbnailUrl)
        put("published_at", publishedAt)
    }
}

/**
 * Central, Zero-Trust Connected Accounts hub inside System Intelligence.
 *
 * - **YouTube:** Native one-tap Google Play Services `Identity.getAuthorizationClient`
 *   (`youtube.readonly`) syncs your real YouTube subscriptions + instant `@handle` channel following,
 *   then pulls real latest videos with 16:9 thumbnails via official zero-quota YouTube Atom RSS.
 * - **Spotify:** OAuth 2.0 PKCE (`si-media://callback/spotify`, `S256`) with tokens encrypted at rest
 *   in Android Keystore AES-256-GCM, plus favorite artists, playlists, and local Spotify notification hints.
 *
 * Exposed to approved apps (like NowBrief) only via Zero-Trust `IndexedFilesProvider`.
 */
object ConnectedAccountsManager {

    private const val TAG = "SI-ConnectedAccounts"
    private const val PREFS_NAME = "si_connected_accounts_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "si_connected_accounts_aes_gcm"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private const val KEY_SPOTIFY_CLIENT_ID = "spotify_client_id"
    private const val KEY_SPOTIFY_ACCESS_ENC = "spotify_access_enc"
    private const val KEY_SPOTIFY_REFRESH_ENC = "spotify_refresh_enc"
    private const val KEY_SPOTIFY_EXPIRES_AT = "spotify_expires_at"
    private const val KEY_SPOTIFY_DISPLAY_NAME = "spotify_display_name"
    private const val KEY_SPOTIFY_ARTISTS = "spotify_fav_artists"
    private const val KEY_SPOTIFY_PLAYLISTS = "spotify_fav_playlists"
    private const val KEY_SPOTIFY_PKCE_VERIFIER = "spotify_pkce_verifier"
    private const val KEY_SPOTIFY_PKCE_STATE = "spotify_pkce_state"
    private const val KEY_SPOTIFY_PKCE_CLIENT = "spotify_pkce_client"

    private const val KEY_YOUTUBE_SIGNED_IN = "youtube_signed_in"
    private const val KEY_YOUTUBE_CHANNEL_TITLE = "youtube_channel_title"
    private const val KEY_YOUTUBE_CHANNELS = "youtube_channels_json"

    const val SPOTIFY_REDIRECT_URI = "si-media://callback/spotify"
    private const val SPOTIFY_AUTH_URL = "https://accounts.spotify.com/authorize"
    private const val SPOTIFY_TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val SPOTIFY_SCOPES = "user-top-read user-read-recently-played playlist-read-private"
    private const val SCOPE_YOUTUBE_READONLY = "https://www.googleapis.com/auth/youtube.readonly"

    private val _lastBanner = MutableStateFlow("")
    val lastBanner: StateFlow<String> = _lastBanner.asStateFlow()

    fun setBanner(message: String) {
        _lastBanner.value = message
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun snapshot(context: Context): ConnectedAccountsSnapshot {
        val p = prefs(context)
        val hasAccess = !p.getString(KEY_SPOTIFY_ACCESS_ENC, null).isNullOrBlank()
        val hasRefresh = !p.getString(KEY_SPOTIFY_REFRESH_ENC, null).isNullOrBlank()
        return ConnectedAccountsSnapshot(
            spotifyClientId = p.getString(KEY_SPOTIFY_CLIENT_ID, "").orEmpty(),
            spotifySignedIn = hasAccess || hasRefresh,
            spotifyDisplayName = p.getString(KEY_SPOTIFY_DISPLAY_NAME, "").orEmpty(),
            spotifyFavoriteArtists = parseStringList(p.getString(KEY_SPOTIFY_ARTISTS, "").orEmpty()),
            spotifyFavoritePlaylists = parseStringList(p.getString(KEY_SPOTIFY_PLAYLISTS, "").orEmpty()),
            youtubeSignedIn = p.getBoolean(KEY_YOUTUBE_SIGNED_IN, false),
            youtubeChannelTitle = p.getString(KEY_YOUTUBE_CHANNEL_TITLE, "").orEmpty(),
            youtubeChannels = parseChannels(p.getString(KEY_YOUTUBE_CHANNELS, "").orEmpty()),
        )
    }

    // ── Spotify OAuth 2.0 PKCE ───────────────────────────────────────

    fun setSpotifyClientId(context: Context, clientId: String) {
        prefs(context).edit().putString(KEY_SPOTIFY_CLIENT_ID, clientId.trim()).apply()
    }

    fun startSpotifyOAuth(activityContext: Context, clientId: String): Result<Unit> {
        val cleanId = clientId.trim()
        if (cleanId.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter your Spotify Client ID first"))
        }
        val verifier = randomUrlSafe(48)
        val challenge = sha256UrlSafe(verifier)
        val state = randomUrlSafe(18)

        prefs(activityContext).edit()
            .putString(KEY_SPOTIFY_CLIENT_ID, cleanId)
            .putString(KEY_SPOTIFY_PKCE_VERIFIER, verifier)
            .putString(KEY_SPOTIFY_PKCE_STATE, state)
            .putString(KEY_SPOTIFY_PKCE_CLIENT, cleanId)
            .apply()

        val uri = Uri.parse(SPOTIFY_AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", cleanId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", SPOTIFY_REDIRECT_URI)
            .appendQueryParameter("scope", SPOTIFY_SCOPES)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .appendQueryParameter("show_dialog", "true")
            .build()

        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
        }
    }

    suspend fun handleSpotifyRedirect(context: Context, callbackUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        val err = callbackUri.getQueryParameter("error")
        if (!err.isNullOrBlank()) {
            val msg = "Spotify sign-in cancelled ($err)"
            _lastBanner.value = msg
            return@withContext Result.failure(IllegalStateException(msg))
        }
        val code = callbackUri.getQueryParameter("code")
        val returnedState = callbackUri.getQueryParameter("state")
        val p = prefs(context)
        val expectedState = p.getString(KEY_SPOTIFY_PKCE_STATE, null)
        val verifier = p.getString(KEY_SPOTIFY_PKCE_VERIFIER, null)
        val clientId = p.getString(KEY_SPOTIFY_PKCE_CLIENT, null)

        if (code.isNullOrBlank() || verifier.isNullOrBlank() || clientId.isNullOrBlank()) {
            val msg = "Incomplete Spotify callback — please retry sign-in"
            _lastBanner.value = msg
            return@withContext Result.failure(IllegalStateException(msg))
        }
        if (!expectedState.isNullOrBlank() && returnedState != expectedState) {
            val msg = "Spotify OAuth state mismatch"
            _lastBanner.value = msg
            return@withContext Result.failure(SecurityException(msg))
        }
        p.edit()
            .remove(KEY_SPOTIFY_PKCE_VERIFIER)
            .remove(KEY_SPOTIFY_PKCE_STATE)
            .remove(KEY_SPOTIFY_PKCE_CLIENT)
            .apply()

        val res = runCatching {
            val body = formEncode(
                mapOf(
                    "grant_type" to "authorization_code",
                    "code" to code,
                    "redirect_uri" to SPOTIFY_REDIRECT_URI,
                    "client_id" to clientId,
                    "code_verifier" to verifier,
                )
            )
            val json = JSONObject(httpPostForm(SPOTIFY_TOKEN_URL, body))
            val access = json.getString("access_token")
            val refresh = json.optString("refresh_token", "")
            val expiresIn = json.optLong("expires_in", 3600L)
            val expiresAt = System.currentTimeMillis() + (expiresIn - 60L).coerceAtLeast(60L) * 1000L
            val displayName = runCatching {
                val me = JSONObject(httpGetAuth("https://api.spotify.com/v1/me", access))
                me.optString("display_name", "").ifBlank { me.optString("id", "") }
            }.getOrDefault("")

            saveSpotifyTokens(context, access, refresh.ifBlank { null }, expiresAt, displayName)
            if (displayName.isNotBlank()) "Connected to Spotify as $displayName" else "Connected to Spotify"
        }
        res.onSuccess { _lastBanner.value = it }
            .onFailure { _lastBanner.value = "Error: ${it.message ?: "Spotify sign-in failed"}" }
        res
    }

    private fun saveSpotifyTokens(
        context: Context,
        accessToken: String,
        refreshToken: String?,
        expiresAtMs: Long,
        displayName: String? = null,
    ) {
        val editor = prefs(context).edit()
            .putString(KEY_SPOTIFY_ACCESS_ENC, encryptString(accessToken))
            .putLong(KEY_SPOTIFY_EXPIRES_AT, expiresAtMs)
        if (!refreshToken.isNullOrBlank()) {
            editor.putString(KEY_SPOTIFY_REFRESH_ENC, encryptString(refreshToken))
        }
        if (!displayName.isNullOrBlank()) {
            editor.putString(KEY_SPOTIFY_DISPLAY_NAME, displayName)
        }
        editor.apply()
    }

    fun disconnectSpotify(context: Context) {
        prefs(context).edit()
            .remove(KEY_SPOTIFY_ACCESS_ENC)
            .remove(KEY_SPOTIFY_REFRESH_ENC)
            .remove(KEY_SPOTIFY_EXPIRES_AT)
            .remove(KEY_SPOTIFY_DISPLAY_NAME)
            .apply()
    }

    fun addSpotifyArtist(context: Context, artist: String) {
        val clean = artist.trim().replace(Regex("\\s+"), " ").take(50)
        if (clean.isBlank()) return
        val p = prefs(context)
        val list = parseStringList(p.getString(KEY_SPOTIFY_ARTISTS, "").orEmpty()).toMutableList()
        if (list.none { it.equals(clean, ignoreCase = true) }) list.add(0, clean)
        p.edit().putString(KEY_SPOTIFY_ARTISTS, serializeStringList(list.take(20))).apply()
    }

    fun removeSpotifyArtist(context: Context, artist: String) {
        val p = prefs(context)
        val list = parseStringList(p.getString(KEY_SPOTIFY_ARTISTS, "").orEmpty())
            .filterNot { it.equals(artist, ignoreCase = true) }
        p.edit().putString(KEY_SPOTIFY_ARTISTS, serializeStringList(list)).apply()
    }

    fun addSpotifyPlaylist(context: Context, url: String) {
        val clean = url.trim().take(200)
        if (clean.isBlank()) return
        val p = prefs(context)
        val list = parseStringList(p.getString(KEY_SPOTIFY_PLAYLISTS, "").orEmpty()).toMutableList()
        if (list.none { it.equals(clean, ignoreCase = true) }) list.add(0, clean)
        p.edit().putString(KEY_SPOTIFY_PLAYLISTS, serializeStringList(list.take(10))).apply()
    }

    fun removeSpotifyPlaylist(context: Context, url: String) {
        val p = prefs(context)
        val list = parseStringList(p.getString(KEY_SPOTIFY_PLAYLISTS, "").orEmpty())
            .filterNot { it.equals(url, ignoreCase = true) }
        p.edit().putString(KEY_SPOTIFY_PLAYLISTS, serializeStringList(list)).apply()
    }

    private fun getValidSpotifyToken(context: Context): String? {
        val p = prefs(context)
        val encAccess = p.getString(KEY_SPOTIFY_ACCESS_ENC, null)
        val encRefresh = p.getString(KEY_SPOTIFY_REFRESH_ENC, null)
        val expiresAt = p.getLong(KEY_SPOTIFY_EXPIRES_AT, 0L)
        val clientId = p.getString(KEY_SPOTIFY_CLIENT_ID, "").orEmpty()

        val access = encAccess?.let { runCatching { decryptString(it) }.getOrNull() }
        if (!access.isNullOrBlank() && System.currentTimeMillis() < expiresAt) return access

        val refresh = encRefresh?.let { runCatching { decryptString(it) }.getOrNull() }
        if (refresh.isNullOrBlank() || clientId.isBlank()) return access

        return runCatching {
            val body = formEncode(
                mapOf(
                    "grant_type" to "refresh_token",
                    "refresh_token" to refresh,
                    "client_id" to clientId,
                )
            )
            val json = JSONObject(httpPostForm(SPOTIFY_TOKEN_URL, body))
            val newAccess = json.getString("access_token")
            val newRefresh = json.optString("refresh_token", "").ifBlank { refresh }
            val expiresIn = json.optLong("expires_in", 3600L)
            val newExpiresAt = System.currentTimeMillis() + (expiresIn - 60L).coerceAtLeast(60L) * 1000L
            saveSpotifyTokens(context, newAccess, newRefresh, newExpiresAt)
            newAccess
        }.onFailure { Log.w(TAG, "Spotify token refresh failed: ${it.message}") }.getOrNull()
    }

    suspend fun fetchPersonalizedSpotifyPick(context: Context, hour: Int): PersonalizedSpotifyPick? = withContext(Dispatchers.IO) {
        val snap = snapshot(context)
        val mood = moodForHour(hour)
        val slotSeed = Calendar.getInstance().get(Calendar.DAY_OF_YEAR) * 6 + (hour / 4)

        // 1. Real Spotify OAuth Top Tracks + Recently Played
        val token = getValidSpotifyToken(context)
        if (!token.isNullOrBlank()) {
            val tracks = mutableListOf<PersonalizedSpotifyPick>()
            runCatching {
                val topJson = JSONObject(httpGetAuth("https://api.spotify.com/v1/me/top/tracks?time_range=short_term&limit=15", token))
                val items = topJson.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        parseSpotifyTrack(items.optJSONObject(i), mood, "From your Spotify top tracks")?.let { tracks.add(it) }
                    }
                }
            }.onFailure { Log.w(TAG, "Spotify top tracks failed: ${it.message}") }

            runCatching {
                val recentJson = JSONObject(httpGetAuth("https://api.spotify.com/v1/me/player/recently-played?limit=15", token))
                val items = recentJson.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val t = items.optJSONObject(i)?.optJSONObject("track")
                        parseSpotifyTrack(t, mood, "Recently played on your Spotify")?.let { tracks.add(it) }
                    }
                }
            }.onFailure { Log.w(TAG, "Spotify recently played failed: ${it.message}") }

            val distinct = tracks.distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}" }
            if (distinct.isNotEmpty()) return@withContext distinct[slotSeed % distinct.size]
        }

        // 2. Saved Spotify playlists via oEmbed
        val playlists = snap.spotifyFavoritePlaylists
        if (playlists.isNotEmpty() && (snap.spotifyFavoriteArtists.isEmpty() || slotSeed % 2 == 0)) {
            val url = playlists[slotSeed % playlists.size]
            runCatching { fetchSpotifyOEmbed(url, mood) }.getOrNull()?.let { return@withContext it }
        }

        // 3. Favorite artists OR recent Spotify playback hints from SI's notification index
        val artists = snap.spotifyFavoriteArtists.ifEmpty {
            extractSpotifyHintsFromIndex(context)
        }
        if (artists.isNotEmpty()) {
            val artist = artists[slotSeed % artists.size]
            runCatching { fetchTrackForArtist(artist, mood, slotSeed) }.getOrNull()?.let { return@withContext it }
        }
        null
    }

    private fun parseSpotifyTrack(obj: JSONObject?, mood: String, reason: String): PersonalizedSpotifyPick? {
        if (obj == null) return null
        val id = obj.optString("id", "").trim()
        val title = obj.optString("name", "").trim().ifBlank { return null }
        val artistsArr = obj.optJSONArray("artists")
        val artist = buildString {
            if (artistsArr != null) {
                for (i in 0 until minOf(2, artistsArr.length())) {
                    val n = artistsArr.optJSONObject(i)?.optString("name", "").orEmpty()
                    if (n.isNotBlank()) {
                        if (isNotEmpty()) append(", ")
                        append(n)
                    }
                }
            }
        }.ifBlank { "Spotify" }
        val thumb = obj.optJSONObject("album")?.optJSONArray("images")
            ?.optJSONObject(0)?.optString("url", "").orEmpty()
        val uri = obj.optString("uri", "").ifBlank { if (id.isNotBlank()) "spotify:track:$id" else "" }
        val web = obj.optJSONObject("external_urls")?.optString("spotify", "")
            ?.ifBlank { if (id.isNotBlank()) "https://open.spotify.com/track/$id" else "" }.orEmpty()
        return PersonalizedSpotifyPick(
            title = title,
            artist = artist,
            mood = mood,
            thumbnailUrl = thumb,
            reason = reason,
            spotifyUri = uri,
            spotifyWebUrl = web,
            sourceLabel = "Your Spotify",
        )
    }

    private fun fetchSpotifyOEmbed(rawUrl: String, mood: String): PersonalizedSpotifyPick? {
        val cleanUrl = rawUrl.trim()
        if (!cleanUrl.contains("spotify.com", ignoreCase = true)) return null
        val enc = URLEncoder.encode(cleanUrl, "UTF-8")
        val json = JSONObject(httpGetPlain("https://open.spotify.com/oembed?url=$enc"))
        val title = json.optString("title", "").trim().ifBlank { return null }
        val thumb = json.optString("thumbnail_url", "").takeIf { it.startsWith("http") }.orEmpty()
        val uri = Regex("""open\.spotify\.com/(track|playlist|album|episode|artist)/([A-Za-z0-9]+)""")
            .find(cleanUrl)?.let { "spotify:${it.groupValues[1]}:${it.groupValues[2]}" }.orEmpty()
        return PersonalizedSpotifyPick(
            title = title,
            artist = "Your saved Spotify playlist",
            mood = mood,
            thumbnailUrl = thumb,
            reason = "From your saved Spotify picks",
            spotifyUri = uri,
            spotifyWebUrl = cleanUrl,
            sourceLabel = "Your playlist",
        )
    }

    private fun fetchTrackForArtist(artist: String, mood: String, seed: Int): PersonalizedSpotifyPick? {
        val enc = URLEncoder.encode(artist, "UTF-8")
        val json = JSONObject(httpGetPlain("https://itunes.apple.com/search?term=$enc&entity=song&limit=10"))
        val results = json.optJSONArray("results") ?: return null
        if (results.length() == 0) return null
        val chosen = results.optJSONObject(seed % results.length()) ?: return null
        val track = chosen.optString("trackName", "").trim().ifBlank { return null }
        val artistName = chosen.optString("artistName", artist).trim()
        val art = chosen.optString("artworkUrl100", "").replace("100x100bb", "600x600bb")
        val q = URLEncoder.encode("$track $artistName", "UTF-8")
        return PersonalizedSpotifyPick(
            title = track,
            artist = artistName,
            mood = mood,
            thumbnailUrl = art,
            reason = "Based on your favorite artists",
            spotifyUri = "spotify:search:$q",
            spotifyWebUrl = "https://open.spotify.com/search/$q",
            sourceLabel = "Your artists",
        )
    }

    private fun extractSpotifyHintsFromIndex(context: Context): List<String> = runCatching {
        val db = IndexDatabase.getInstance(context)
        db.queryRecent(type = IndexedType.NOTIFICATION, limit = 40)
            .filter { "${it.subtitle} ${it.tags} ${it.bodyText}".contains("spotify", ignoreCase = true) }
            .mapNotNull { it.subtitle.split("·", "•", "-").firstOrNull()?.trim() }
            .filter { it.length in 2..36 && !it.equals("spotify", ignoreCase = true) }
            .distinct()
            .take(5)
    }.getOrDefault(emptyList())

    // ── YouTube: Native One-Tap Google Sign-In + Instant @Handle Channels ──

    suspend fun authorizeYouTubeGoogle(context: Context): YouTubeAuthOutcome = withContext(Dispatchers.IO) {
        runCatching {
            val req = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(SCOPE_YOUTUBE_READONLY)))
                .build()
            val res = Identity.getAuthorizationClient(context.applicationContext).authorize(req).await()
            if (res.hasResolution() && res.pendingIntent != null) {
                YouTubeAuthOutcome.NeedsConsent(res.pendingIntent!!)
            } else {
                val token = res.accessToken
                if (!token.isNullOrBlank()) {
                    YouTubeAuthOutcome.Authorized(token)
                } else {
                    YouTubeAuthOutcome.Error("Google authorization did not return a YouTube token")
                }
            }
        }.getOrElse { err ->
            val msg = err.message.orEmpty()
            val friendly = if (msg.contains("10:") || msg.contains("DEVELOPER_ERROR", ignoreCase = true)) {
                "Enable YouTube Data API v3 in your Google Cloud project for com.nessuno6.systemintelligence (same Android OAuth client used for Drive backup)."
            } else {
                msg.ifBlank { "YouTube Google Sign-In failed" }
            }
            YouTubeAuthOutcome.Error(friendly)
        }
    }

    fun parseYouTubeConsentResult(context: Context, data: Intent?): Result<String> = runCatching {
        val res = Identity.getAuthorizationClient(context.applicationContext).getAuthorizationResultFromIntent(data)
        val token = res.accessToken
        require(!token.isNullOrBlank()) { "YouTube sign-in was cancelled or returned no token" }
        token
    }

    suspend fun syncYouTubeSubscriptionsWithToken(context: Context, accessToken: String): Result<Pair<String, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val myTitle = runCatching {
                val ch = JSONObject(httpGetAuth("https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true", accessToken))
                ch.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("snippet")?.optString("title", "").orEmpty()
            }.getOrDefault("")

            val subJson = JSONObject(
                httpGetAuth(
                    "https://www.googleapis.com/youtube/v3/subscriptions?part=snippet&mine=true&maxResults=25&order=relevance",
                    accessToken,
                )
            )
            val items = subJson.optJSONArray("items")
            val synced = mutableListOf<ConnectedYouTubeChannel>()
            if (items != null) {
                for (i in 0 until items.length()) {
                    val snippet = items.optJSONObject(i)?.optJSONObject("snippet") ?: continue
                    val id = snippet.optJSONObject("resourceId")?.optString("channelId", "").orEmpty().trim()
                    val title = snippet.optString("title", "").trim()
                    if (id.isNotBlank()) {
                        synced.add(ConnectedYouTubeChannel(channelId = id, title = title.ifBlank { id }, fromOAuth = true))
                    }
                }
            }
            val p = prefs(context)
            val existingManual = parseChannels(p.getString(KEY_YOUTUBE_CHANNELS, "").orEmpty()).filterNot { it.fromOAuth }
            val merged = (synced + existingManual).distinctBy { it.channelId }.take(30)
            p.edit()
                .putBoolean(KEY_YOUTUBE_SIGNED_IN, true)
                .putString(KEY_YOUTUBE_CHANNEL_TITLE, myTitle)
                .putString(KEY_YOUTUBE_CHANNELS, serializeChannels(merged))
                .apply()
            myTitle to synced.size
        }
    }

    fun disconnectYouTube(context: Context) {
        val p = prefs(context)
        val manualOnly = parseChannels(p.getString(KEY_YOUTUBE_CHANNELS, "").orEmpty()).filterNot { it.fromOAuth }
        p.edit()
            .putBoolean(KEY_YOUTUBE_SIGNED_IN, false)
            .remove(KEY_YOUTUBE_CHANNEL_TITLE)
            .putString(KEY_YOUTUBE_CHANNELS, serializeChannels(manualOnly))
            .apply()
    }

    suspend fun resolveAndAddYouTubeChannel(context: Context, rawInput: String): Result<ConnectedYouTubeChannel> = withContext(Dispatchers.IO) {
        val clean = rawInput.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("Enter a YouTube @handle or channel URL"))
        runCatching {
            val directId = Regex("""(UC[A-Za-z0-9_-]{20,})""").find(clean)?.groupValues?.get(1)
            val resolved = if (directId != null) {
                val title = fetchChannelTitleFromFeed(directId) ?: clean
                ConnectedYouTubeChannel(channelId = directId, title = title, fromOAuth = false)
            } else {
                val handle = when {
                    clean.contains("youtube.com/@", ignoreCase = true) ->
                        "@" + clean.substringAfter("@").substringBefore("/").substringBefore("?")
                    clean.startsWith("@") -> clean.substringBefore("/").substringBefore(" ")
                    else -> "@" + clean.replace(" ", "")
                }
                val html = httpGetPlain(
                    url = "https://www.youtube.com/$handle",
                    headers = mapOf(
                        "User-Agent" to "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36",
                        "Cookie" to "CONSENT=YES+cb.20210328-17-p0.en+FX+667",
                        "Accept-Language" to "en-US,en;q=0.9",
                    ),
                )
                val channelId = Regex(""""externalId"\s*:\s*"(UC[A-Za-z0-9_-]{20,})"""").find(html)?.groupValues?.get(1)
                    ?: Regex("""channel_id=(UC[A-Za-z0-9_-]{20,})""").find(html)?.groupValues?.get(1)
                    ?: Regex(""""browseId"\s*:\s*"(UC[A-Za-z0-9_-]{20,})"""").find(html)?.groupValues?.get(1)
                    ?: throw IllegalStateException("Could not find channel for $handle")
                val feedTitle = fetchChannelTitleFromFeed(channelId)
                    ?: Regex("""<title>(.*?)\s*-\s*YouTube</title>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)?.trim()
                    ?: handle
                ConnectedYouTubeChannel(channelId = channelId, title = decodeXml(feedTitle), handle = handle, fromOAuth = false)
            }
            val p = prefs(context)
            val existing = parseChannels(p.getString(KEY_YOUTUBE_CHANNELS, "").orEmpty())
            val merged = (listOf(resolved) + existing).distinctBy { it.channelId }.take(30)
            p.edit().putString(KEY_YOUTUBE_CHANNELS, serializeChannels(merged)).apply()
            resolved
        }
    }

    fun removeYouTubeChannel(context: Context, channelId: String) {
        val p = prefs(context)
        val kept = parseChannels(p.getString(KEY_YOUTUBE_CHANNELS, "").orEmpty()).filterNot { it.channelId == channelId }
        p.edit().putString(KEY_YOUTUBE_CHANNELS, serializeChannels(kept)).apply()
    }

    suspend fun fetchPersonalizedYouTubePicks(context: Context, maxResults: Int = 3): List<PersonalizedYouTubePick> = withContext(Dispatchers.IO) {
        val channels = snapshot(context).youtubeChannels
        if (channels.isEmpty()) return@withContext emptyList()
        val dayOffset = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val sampled = if (channels.size <= 10) channels else {
            channels.indices.map { i -> channels[(i + dayOffset) % channels.size] }.take(10)
        }
        val entries = withTimeoutOrNull(6_000L) {
            coroutineScope {
                sampled.map { ch -> async { fetchLatestFromChannelFeed(ch) } }.awaitAll().flatten()
            }
        }.orEmpty()
        entries.sortedByDescending { it.second }
            .distinctBy { it.first.channel.lowercase() }
            .take(maxResults)
            .map { it.first }
    }

    private fun fetchLatestFromChannelFeed(channel: ConnectedYouTubeChannel): List<Pair<PersonalizedYouTubePick, Long>> = runCatching {
        val xml = httpGetPlain("https://www.youtube.com/feeds/videos.xml?channel_id=${channel.channelId}")
        val entryRegex = Regex("""<entry>(.*?)</entry>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val out = mutableListOf<Pair<PersonalizedYouTubePick, Long>>()
        for (m in entryRegex.findAll(xml)) {
            val block = m.groupValues[1]
            val videoId = extractTag(block, "yt:videoId").ifBlank { continue }
            val title = decodeXml(extractTag(block, "title")).ifBlank { continue }
            val author = decodeXml(extractTag(block, "name")).ifBlank { channel.title }
            val pubMs = parseIso8601(extractTag(block, "published"))
            val thumb = Regex("""<media:thumbnail[^>]*url=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.get(1) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            out.add(
                PersonalizedYouTubePick(
                    title = title,
                    channel = author,
                    videoId = videoId,
                    videoUrl = "https://www.youtube.com/watch?v=$videoId",
                    thumbnailUrl = thumb,
                    publishedAt = formatRelative(pubMs),
                ) to pubMs
            )
            if (out.size >= 2) break
        }
        out
    }.getOrDefault(emptyList())

    private fun fetchChannelTitleFromFeed(channelId: String): String? = runCatching {
        val xml = httpGetPlain("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
        extractTag(xml.substringBefore("<entry>"), "title").takeIf { it.isNotBlank() }?.let(::decodeXml)
    }.getOrNull()

    // ── Keystore AES-256-GCM encryption ──────────────────────────────

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encryptString(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val out = ByteArray(1 + iv.size + ct.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ct, 0, out, 1 + iv.size, ct.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decryptString(encoded: String): String {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = raw[0].toInt() and 0xFF
        val iv = raw.copyOfRange(1, 1 + ivLen)
        val ct = raw.copyOfRange(1 + ivLen, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    // ── Helpers ──────────────────────────────────────────────────────

    private fun randomUrlSafe(byteCount: Int): String {
        val b = ByteArray(byteCount)
        SecureRandom().nextBytes(b)
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun sha256UrlSafe(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun formEncode(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    private fun httpPostForm(url: String, formBody: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(formBody) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) {
            val detail = runCatching { JSONObject(text).optString("error_description", text.take(120)) }.getOrDefault(text.take(120))
            throw IllegalStateException("HTTP $code: $detail")
        }
        return text
    }

    private fun httpGetAuth(url: String, bearer: String): String =
        httpGetPlain(url, mapOf("Authorization" to "Bearer $bearer", "Accept" to "application/json"))

    private fun httpGetPlain(url: String, headers: Map<String, String> = emptyMap()): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 7000
            readTimeout = 7000
            setRequestProperty("User-Agent", "SystemIntelligence/2.27")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        if (code !in 200..299) throw IllegalStateException("HTTP $code")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun extractTag(block: String, name: String): String {
        val p = Regex("""<$name[^>]*>(?:<!\[CDATA\[)?(.*?)(?:]]>)?</$name>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        return p.find(block)?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun decodeXml(raw: String): String = raw
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ").trim()

    private fun parseIso8601(raw: String): Long {
        if (raw.isBlank()) return 0L
        for (fmt in listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ssZ")) {
            val t = runCatching { SimpleDateFormat(fmt, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(raw)?.time }.getOrNull()
            if (t != null) return t
        }
        return 0L
    }

    private fun formatRelative(ts: Long): String {
        if (ts <= 0L) return ""
        val min = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
        return when {
            min < 60L -> "${min.coerceAtLeast(1L)}m ago"
            min < 1440L -> "${min / 60L}h ago"
            min < 10080L -> "${min / 1440L}d ago"
            else -> "${min / 10080L}w ago"
        }
    }

    private fun moodForHour(hour: Int): String = when {
        hour < 6 -> "Late night"
        hour < 12 -> "Morning"
        hour < 17 -> "Afternoon"
        hour < 21 -> "Evening"
        else -> "Night"
    }

    private fun parseStringList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it, "").trim().takeIf { s -> s.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    private fun serializeStringList(list: List<String>): String = JSONArray().apply { list.forEach { put(it) } }.toString()

    private fun parseChannels(raw: String): List<ConnectedYouTubeChannel> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id", "").trim().ifBlank { return@mapNotNull null }
                ConnectedYouTubeChannel(
                    channelId = id,
                    title = o.optString("title", id).ifBlank { id },
                    handle = o.optString("handle", ""),
                    fromOAuth = o.optBoolean("oauth", false),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeChannels(channels: List<ConnectedYouTubeChannel>): String = JSONArray().apply {
        channels.forEach { ch ->
            put(
                JSONObject().apply {
                    put("id", ch.channelId)
                    put("title", ch.title)
                    if (ch.handle.isNotBlank()) put("handle", ch.handle)
                    if (ch.fromOAuth) put("oauth", true)
                }
            )
        }
    }.toString()
}
