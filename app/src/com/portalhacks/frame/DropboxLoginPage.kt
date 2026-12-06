package com.portalhacks.frame

import android.content.Context
import android.util.Log
import java.io.IOException
import java.net.URLDecoder

/**
 * The phone page for the Dropbox login, served by [LocalDropServer] at `/dropbox`.
 *
 * Dropbox accepts only HTTPS or `localhost` redirect URIs, and the frame's LAN address is
 * neither. So the page sends the user to Dropbox, Dropbox shows a code, and the user pastes
 * the code back into this page. The form posts to `/dropbox/code`.
 */
internal object DropboxLoginPage {
    private const val TAG = "PortalFrame"
    const val MAX_FORM_BYTES = 4096

    /** The login page with an optional [message]. */
    fun page(
        ctx: Context,
        token: String,
        message: String?,
    ): ByteArray {
        val body =
            when {
                !DropboxAuth.isConfigured() ->
                    "<p>This build of Frame has no Dropbox app key, so Dropbox is not available.</p>"
                // Show no login form while an account is connected. Otherwise a LAN client
                // with the drop token could replace the account. Disconnect on the frame first.
                DropboxAuth.isConnected(ctx) ->
                    "<p>Frame is connected to Dropbox as <b>${esc(DropboxAuth.accountName(ctx).orEmpty())}</b>.</p>" +
                        "<p>On the frame, open <b>Settings</b> and choose a folder.</p>"
                else -> form(ctx, token, message)
            }
        return wrap(body).toByteArray(Charsets.UTF_8)
    }

    /** Handle the posted form: exchange the code for tokens and return the result page. */
    fun submit(
        ctx: Context,
        token: String,
        form: ByteArray,
    ): ByteArray {
        if (DropboxAuth.isConnected(ctx)) return page(ctx, token, null)
        val code = field(String(form, Charsets.UTF_8), "code")?.trim().orEmpty()
        if (code.isEmpty()) return page(ctx, token, "Paste the code from Dropbox, then tap Connect.")
        return try {
            DropboxAuth.finishLogin(ctx, code)
            page(ctx, token, null)
        } catch (e: IOException) {
            Log.w(TAG, "dropbox: login failed", e)
            page(ctx, token, "Dropbox did not accept that code. Open the Dropbox link again and get a new code.")
        }
    }

    private fun form(
        ctx: Context,
        token: String,
        message: String?,
    ): String {
        val note = if (message != null) "<p class=\"msg\">${esc(message)}</p>" else ""
        return """
            $note
            <ol>
              <li><a class="btn" href="${esc(DropboxAuth.authorizeUrl(ctx))}" target="_blank" rel="noopener">
                Log in to Dropbox</a><br>Approve access. Dropbox then shows a code.</li>
              <li>Copy the code and paste it here:
                <form method="post" action="/dropbox/code?k=${esc(token)}">
                  <input name="code" autocomplete="off" autocapitalize="off" spellcheck="false"
                    placeholder="Code from Dropbox" required>
                  <button class="btn" type="submit">Connect</button>
                </form>
              </li>
            </ol>
            <p class="small">Frame can only read your files. It cannot change or delete them.</p>
            """.trimIndent()
    }

    private fun wrap(body: String): String =
        """
        <!doctype html><html lang="en"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Connect Dropbox to Frame</title>
        <style>
          :root { color-scheme: dark; }
          body { margin:0; padding:28px; max-width:520px; margin:auto; line-height:1.5;
            font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;
            background:#0d0f12; color:#f3f4f6; font-size:17px; }
          h1 { font-size:24px; }
          li { margin-bottom:24px; }
          .btn { display:inline-block; background:#0467df; color:#fff; border:0; border-radius:12px;
            padding:14px 20px; font-size:17px; text-decoration:none; margin:8px 0; }
          input { width:100%; box-sizing:border-box; padding:14px; font-size:17px; border-radius:12px;
            border:1px solid #333; background:#1a1d22; color:#f3f4f6; margin:8px 0; }
          .msg { background:#3a1d1d; padding:12px 16px; border-radius:12px; }
          .small { color:#9ca3af; font-size:14px; }
        </style></head><body>
        <h1>Connect Dropbox to Frame</h1>
        $body
        </body></html>
        """.trimIndent()

    private fun field(
        form: String,
        name: String,
    ): String? {
        for (kv in form.split("&")) {
            val eq = kv.indexOf('=')
            if (eq > 0 && kv.substring(0, eq) == name) return URLDecoder.decode(kv.substring(eq + 1), "UTF-8")
        }
        return null
    }

    private fun esc(s: String): String {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}
