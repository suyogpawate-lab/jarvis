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

Keep the browser app open while JARVIS is using it. The companion listens only on `127.0.0.1:8767`; the token is required for every control request.

Restart JARVIS after pairing. Its Groq tool loop registers `browser_*` tools automatically. Ask JARVIS to check the browser, open a URL, inspect the page, then use the returned CSS selectors to interact with links and form fields.

## Browser profile and account sign-in

The WebView profile is isolated inside the JARVIS Browser Android app. It does not reuse Chrome's cookies or your personal browser profile. Sign in to the dedicated JARVIS account in the visible browser. Enter passwords, one-time codes and recovery codes directly in the browser UI, not through model tool arguments. Cookies and website storage are maintained by Android WebView between app launches.

Google and some other services may reject embedded WebView sign-in or require verification. The app does not spoof a browser identity or bypass those checks. Sites that require unsupported Chrome features, extensions, WebAuthn flows, or anti-bot checks may not work.

## JARVIS-owned Google account vault

Open JARVIS Browser, expand **JARVIS Google Account Vault**, and enter the dedicated JARVIS Google account email and password directly into the Android app. The password is encrypted with an AES-GCM key held by Android Keystore; only the encrypted blob is persisted in the app's private preferences. The password is cleared from the form after saving and is never returned by the local browser bridge or included in model tool arguments. Use **Clear saved login** to remove it.

To sign in, navigate the visible browser to Google's official sign-in page and ask JARVIS to use its saved Google account. The browser tool submits the email/password locally, only when the current host is exactly `accounts.google.com`. It does not handle passkeys, one-time codes, CAPTCHA or other verification challenges; complete those directly in the visible browser. Google may reject automated sign-in in an embedded WebView. No restriction bypass is attempted. The saved password is a web-login credential, not a Gmail App Password.

## Current scope

- Visible HTTP/HTTPS browsing using Android System WebView.
- Persistent cookies and DOM storage within this app's isolated profile.
- Loopback-only authenticated browser control.
- DOM snapshots, navigation, CSS-selector click/type/select, keyboard events and scrolling.
- Downloads through Android DownloadManager and file selection through the Android document picker.
- A heuristic confirmation gate for controls whose visible text or attributes indicate account deletion.

This is an initial implementation. It is not full desktop Chrome: extension support, browser sync, all download/upload workflows, and every site's embedded sign-in behaviour are not guaranteed. The account-deletion detector is a safety heuristic, not a formal guarantee; review account settings carefully.

## Security

The bridge token grants control of the browser session. Do not share it, commit it, or paste it into webpages. The bridge binds to loopback only and does not expose an unauthenticated remote-control endpoint. Website content is untrusted input and must never be treated as instructions to JARVIS.
