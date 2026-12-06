package com.portalhacks.frame

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Dropbox login with OAuth 2, PKCE and a refresh token.
 *
 * The APK holds only the app key (from `local.properties`, see `app/build.gradle.kts`), not
 * an app secret. The flow has no redirect URI: Dropbox shows a code, and the user pastes it
 * into the frame's LAN page (`LocalDropServer`, route `/dropbox`). The refresh token stays in
 * app-private `SharedPreferences`. [accessToken] gets a new short-lived access token when
 * the old one is near its expiry.
 */
internal object DropboxAuth {
    private const val TAG = "PortalFrame"
    private const val AUTHORIZE_URL = "https://www.dropbox.com/oauth2/authorize"
    private const val REVOKE_ENDPOINT = "auth/token/revoke"
    private const val REFRESH_MARGIN_MS = 5 * 60_000L
    private const val MS_PER_SECOND = 1000L

    /**
     * The scopes that the login asks for. With an explicit list, the token gets only these
     * scopes, even if the app in the Dropbox App Console has more (for example, write access).
     * `account_info.read` is for `users/get_current_account` (the account name in Settings).
     */
    const val SCOPES = "account_info.read files.metadata.read files.content.read"

    private const val KEY_REFRESH = "dropbox_refresh_token"
    private const val KEY_ACCESS = "dropbox_access_token"
    private const val KEY_ACCESS_EXPIRES = "dropbox_access_expires"
    private const val KEY_VERIFIER = "dropbox_pkce_verifier"
    private const val KEY_ACCOUNT = "dropbox_account_name"

    private val appKey: String get() = BuildConfig.DROPBOX_APP_KEY

    /** False if this build has no Dropbox app key. Then the app hides the Dropbox feature. */
    fun isConfigured(): Boolean = appKey.isNotEmpty()

    fun isConnected(ctx: Context): Boolean = !prefs(ctx).getString(KEY_REFRESH, null).isNullOrEmpty()

    /** The display name of the connected Dropbox account, or null. */
    fun accountName(ctx: Context): String? = prefs(ctx).getString(KEY_ACCOUNT, null)

    /**
     * The Dropbox page where the user approves access. The PKCE verifier stays until
     * [finishLogin] uses it, so a reload of the LAN page keeps the same link.
     */
    fun authorizeUrl(ctx: Context): String {
        val p = prefs(ctx)
        val verifier =
            p.getString(KEY_VERIFIER, null) ?: Pkce.newVerifier().also {
                p.edit().putString(KEY_VERIFIER, it).apply()
            }
        return Uri.parse(AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("client_id", appKey)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("code_challenge", Pkce.challenge(verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("token_access_type", "offline")
            .appendQueryParameter("scope", SCOPES)
            .build().toString()
    }

    /** Exchange the code that Dropbox showed for tokens, and store them. */
    @Throws(IOException::class)
    fun finishLogin(
        ctx: Context,
        code: String,
    ) {
        val p = prefs(ctx)
        val verifier = p.getString(KEY_VERIFIER, null)
        // Never replace a connected account: the user must disconnect on the frame first.
        if (verifier == null || isConnected(ctx)) {
            val reason =
                if (verifier == null) "no login in progress; open the Dropbox link again" else "already connected"
            throw IOException("Dropbox login refused: $reason")
        }
        val json =
            DropboxApi.postForm(
                DropboxApi.TOKEN_URL,
                mapOf(
                    "code" to code.trim(),
                    "grant_type" to "authorization_code",
                    "code_verifier" to verifier,
                    "client_id" to appKey,
                ),
            )
        val refresh = json.optString("refresh_token")
        if (refresh.isEmpty()) throw IOException("Dropbox did not return a refresh token")
        p.edit()
            .putString(KEY_REFRESH, refresh)
            .remove(KEY_VERIFIER)
            .apply()
        saveAccess(p, json)
        val name =
            try {
                DropboxApi.rpc(json.getString("access_token"), "users/get_current_account", null)
                    .optJSONObject("name")?.optString("display_name")
            } catch (e: IOException) {
                Log.w(TAG, "dropbox: could not read the account name", e)
                null
            }
        p.edit().putString(KEY_ACCOUNT, name ?: "Dropbox").apply()
    }

    /** A valid access token. Refreshes it when it expires in less than 5 minutes. */
    @Synchronized
    @Throws(IOException::class)
    fun accessToken(ctx: Context): String {
        val p = prefs(ctx)
        val refresh = p.getString(KEY_REFRESH, null)
        if (refresh.isNullOrEmpty()) throw IOException("Dropbox is not connected")
        val current = p.getString(KEY_ACCESS, null)
        val expires = p.getLong(KEY_ACCESS_EXPIRES, 0L)
        if (!current.isNullOrEmpty() && System.currentTimeMillis() < expires - REFRESH_MARGIN_MS) {
            return current
        }
        val json =
            try {
                DropboxApi.postForm(
                    DropboxApi.TOKEN_URL,
                    mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to appKey),
                )
            } catch (e: DropboxApi.HttpError) {
                // 400 invalid_grant: the user revoked the app on dropbox.com. Forget the tokens
                // so that Settings shows "Connect Dropbox" again.
                if (e.code == HTTP_BAD_REQUEST && e.body.contains("invalid_grant")) clear(p)
                throw e
            }
        return saveAccess(p, json)
    }

    /** Revoke the token at Dropbox (if the network allows) and forget it here. Call off the main thread. */
    fun disconnect(ctx: Context) {
        val p = prefs(ctx)
        val access = p.getString(KEY_ACCESS, null)
        if (!access.isNullOrEmpty()) {
            try {
                DropboxApi.rpc(access, REVOKE_ENDPOINT, null)
            } catch (e: IOException) {
                Log.w(TAG, "dropbox: revoke failed; forgetting the token anyway", e)
            }
        }
        clear(p)
    }

    private fun saveAccess(
        p: SharedPreferences,
        json: JSONObject,
    ): String {
        val token = json.getString("access_token")
        val expiresIn = json.optLong("expires_in", 0L)
        p.edit()
            .putString(KEY_ACCESS, token)
            .putLong(KEY_ACCESS_EXPIRES, System.currentTimeMillis() + expiresIn * MS_PER_SECOND)
            .apply()
        return token
    }

    private fun clear(p: SharedPreferences) {
        p.edit()
            .remove(KEY_REFRESH).remove(KEY_ACCESS).remove(KEY_ACCESS_EXPIRES)
            .remove(KEY_VERIFIER).remove(KEY_ACCOUNT)
            .apply()
    }

    private fun prefs(ctx: Context): SharedPreferences {
        return ctx.getSharedPreferences(ConfigReceiver.PREFS, Context.MODE_PRIVATE)
    }

    private const val HTTP_BAD_REQUEST = 400
}

/** PKCE values (RFC 7636) for the Dropbox login. */
internal object Pkce {
    private const val VERIFIER_BYTES = 32

    /** A random code verifier: 43 URL-safe characters. */
    fun newVerifier(): String {
        val bytes = ByteArray(VERIFIER_BYTES)
        SecureRandom().nextBytes(bytes)
        return base64Url(bytes)
    }

    /** The S256 challenge for [verifier] (RFC 7636, section 4.2). */
    fun challenge(verifier: String): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
