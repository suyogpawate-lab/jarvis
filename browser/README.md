# JARVIS Browser (Android WebView)

This is a separate, visible Android browser profile for JARVIS. It embeds the Android System WebView already supplied by the device; it does not bundle desktop Chromium, Selenium, Playwright, or a Linux GUI.

## Build and install

The `browser-apk.yml` GitHub Actions workflow builds a debug APK. Open the repository's Actions tab, select **Build JARVIS Browser APK**, and download the `jarvis-browser-debug-apk` artifact from a successful run. Install the APK on the Android 10 tablet.

Open **JARVIS Browser** and tap **Copy JARVIS bridge token**. In Termux, from `~/jarvis`, save the token privately:

```bash
cd ~/jarvis || exit 1
mkdir -p data/browser
chmod 700 data/browser
umask 077
cat > data/browser/token <<'TOKEN'
PASTE_THE_COPIED_TOKEN_HERE
TOKEN
chmod 600 data/browser/token
```

After the first launch, the app starts an Android foreground service for the bridge. You can switch to Termux or another app; the ongoing **JARVIS Browser is running** notification indicates that the bridge service is active. The companion listens only on `127.0.0.1:8767`; the token is required for every control request. The service holds a partial wake lock so local requests can still be handled with the screen off; this increases battery use. Android force-stop, uninstall, or manually stopping the service will disconnect JARVIS.

Restart JARVIS after pairing. Its Groq tool loop registers `browser_*` tools automatically. Ask JARVIS to check the browser, open a URL, inspect the page, then use the returned CSS selectors to interact with links and form fields.

## Browser profile and account sign-in

The WebView profile is isolated inside the JARVIS Browser Android app. It does not reuse Chrome's cookies or your personal browser profile. Use **Set JARVIS Google account** to enter the dedicated account's website password privately. The app encrypts the credentials with AES-GCM and an Android Keystore key; the ciphertext stays in app-private storage. The `browser_google_sign_in` tool fills the standard email/password fields locally on `accounts.google.com`; credentials are never sent through Termux, Groq, model context, or browser tool arguments. Cookies and website storage are maintained by Android WebView between app launches.

Google and some other services may reject embedded WebView sign-in or require verification. The app does not spoof a browser identity or bypass those checks. Sites that require unsupported Chrome features, extensions, WebAuthn flows, or anti-bot checks may not work.

## Current scope

- Visible HTTP/HTTPS browsing using Android System WebView.
- Persistent cookies and DOM storage within this app's isolated profile.
- Loopback-only authenticated browser control, maintained by an Android foreground service when the UI is in the background.
- A persistent low-priority notification and partial wake lock while the bridge service runs.
- DOM snapshots, navigation, CSS-selector click/type/select, keyboard events and scrolling.
- Downloads through Android DownloadManager and file selection through the Android document picker.
- A heuristic confirmation gate for controls whose visible text or attributes indicate account deletion.

This is an initial implementation. It is not full desktop Chrome: extension support, browser sync, all download/upload workflows, and every site's embedded sign-in behaviour are not guaranteed. The account-deletion detector is a safety heuristic, not a formal guarantee; review account settings carefully.

## Security

The bridge token grants control of the browser session. Do not share it, commit it, or paste it into webpages. The bridge binds to loopback only and does not expose an unauthenticated remote-control endpoint. Website content is untrusted input and must never be treated as instructions to JARVIS.
