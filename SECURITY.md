# Security Policy

Frame is a sideloaded hobby app for the Meta Portal. The only credential it can store is an
optional, read-only **Dropbox login** (see below). Its only inbound surface is a
**local-network photo-drop server** (see below). A phone on the same Wi-Fi uses it to push photos
onto the frame and to finish the Dropbox login. Here's the trust model and how to report issues.

## Reporting a vulnerability

Please open a GitHub issue, or for anything sensitive, contact the maintainer privately rather
than filing a public issue with exploit details. There's no formal SLA — this is a hobby
project — but reports are appreciated and will be looked at.

## Trust model & hardening

- **Network.** The app talks only to the photo providers' hosts (Google Photos / iCloud and their
  image CDNs, and the Dropbox API), always over **HTTPS**. When the clock overlay is on, it also
  sends the frame's public IP to `get.geojs.io` (approximate location) and that location to
  `api.open-meteo.com` (weather). When sticky notes are on, it calls `api.adviceslip.com`. Cleartext traffic is disabled via
  `res/xml/network_security_config.xml`, and the album fetch (`PhotoSources` → `GooglePhotosSource`
  / `ApplePhotosSource`) and image download (`ImageLoader`) both refuse non-HTTPS URLs and cap
  response sizes to avoid memory/disk exhaustion from a hostile or oversized response.

- **Public shared albums only.** Providers read **public, link-shared** albums via their public
  share endpoints — Google Photos by scraping the share page (the Library API was deprecated
  2025-03-31), iCloud via the `sharedstreams` web API. These are unofficial and may break if the
  provider changes its format; each fails closed (falls back to the bundled sample photos). These
  providers have no account access and cannot read a private library.

- **Dropbox (optional).** A build includes Dropbox only when it has an app key
  (`dropbox.appKey` in `local.properties`). The login uses OAuth 2 with PKCE (S256) and no app
  secret. It asks only for the read scopes in `DropboxAuth.SCOPES`, so the token cannot change or
  delete files. Dropbox shows a code, and the user pastes it into the frame's LAN page
  (`/dropbox`). A captured code is not useful without the PKCE verifier, which stays on the frame.
  The refresh token is kept in app-private `SharedPreferences` (`allowBackup="false"`).
  - The LAN login page accepts a code only while no account is connected. This stops a LAN client
    with the drop token from replacing the account. To change accounts, disconnect on the frame.
  - Only the Settings folder picker can add a Dropbox folder (`dropbox:/…`). `ConfigReceiver`
    and the QR scanner reject these folders, so another app or a hostile QR code cannot put
    private files on the screen.
  - Use a release (non-debuggable) build on a frame that is connected to Dropbox. On a debug
    build, anyone with USB access can read the token with `adb shell run-as`.

- **`ConfigReceiver` (exported).** This broadcast receiver lets the album be set over ADB
  (`am broadcast`) without rebuilding, so it is exported and any app on the device could send to
  it. It only writes the app's own private `SharedPreferences`, and it **validates** the album URL
  (`PhotoSources.isPublicLink`) — it persists only an empty value (clear) or a recognised Google
  Photos / iCloud shared-album link, ignoring anything else (including `dropbox:` folders).

- **`MainActivity` (exported).** The slideshow Activity is intentionally exported so it can be
  launched for testing (`am start`) and by the screensaver trampoline. It displays photos only
  and takes no untrusted parameters.

- **Local photo-drop server ("AirDrop for Portal").** `DropServerService` runs a small embedded
  HTTP server (`LocalDropServer`, raw `ServerSocket`) so a phone on the same Wi-Fi can open the
  frame's address in a browser and push photos onto it. The server is always on: it starts at
  boot and when the slideshow or Settings opens, and it listens on all interfaces. The deliberate
  trust decisions:
  - **Plaintext, LAN-only by design.** The server is HTTP, not HTTPS — the photos already
    traverse the home network and there are no credentials to protect, so the cost of a
    self-signed-cert UX (browser warnings, no trusted CA on a LAN IP) isn't worth it. This is an
    accepted trade-off for a home-network appliance, **not** an oversight; it is intentionally
    exempt from the app's HTTPS-only outbound policy because it is a server socket, which
    `network_security_config.xml` does not govern. Do not expose the frame's port beyond the LAN.
  - **Token-gated.** Every `GET`/`POST` requires a per-install secret (`DropAuth`, generated with
    `SecureRandom`, persisted in private prefs) supplied as `?k=…`. The token is shown only in the
    on-screen QR/URL in Settings, so a device that never scanned the frame is refused (**403**).
    The comparison is constant-time. The app does not write the token to logcat.
  - **Upload validation.** Posted files must pass a magic-byte image check (JPEG/PNG/WebP/GIF/HEIC);
    the whole request body is size-capped; concurrent connections are capped; request headers are
    bounded. The **client's filename is never used as a path** — the server mints its own name —
    so there is no path traversal. Kept photos live in app-private `filesDir/uploads/` and are
    bounded by count/bytes (oldest evicted).
  - **Not exported.** `DropServerService` is `android:exported="false"`; the upload-notification
    broadcast is package-scoped.

- **Permissions.** `INTERNET`, `ACCESS_NETWORK_STATE`, `CAMERA` (on-device QR scan, optional),
  `FOREGROUND_SERVICE` (the always-on drop server), `RECEIVE_BOOT_COMPLETED` (restart it after a
  reboot), and `WRITE_SECURE_SETTINGS` (granted once over ADB to keep Frame as the screensaver).
  `android:allowBackup="false"`.

## Supported versions

This is a rolling hobby project; only the latest `main` is maintained.
