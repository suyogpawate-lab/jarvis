package lab.suyog.jarvisbrowser;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.SslErrorHandler;
import android.net.http.SslError;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity {
    private static final int PORT = 8767;
    private static final int FILE_PICKER = 7301;
    private WebView web;
    private EditText address;
    private TextView status;
    private String token;
    private volatile boolean loading = false;
    private volatile String currentUrl = "about:blank";
    private volatile String currentTitle = "JARVIS Browser";
    private volatile boolean serverRunning = false;
    private ValueCallback<Uri[]> fileCallback;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xff172033);
        getWindow().setNavigationBarColor(0xff101827);
        token = getPreferences(MODE_PRIVATE).getString("bridge_token", "");
        if (token.isEmpty()) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            token = android.util.Base64.encodeToString(bytes,
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
            getPreferences(MODE_PRIVATE).edit().putString("bridge_token", token).apply();
        }
        buildUi();
        startBridge();
        openUrl(getIntent() != null && getIntent().getDataString() != null ? getIntent().getDataString() : "https://www.google.com");
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff101827);

        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(8, 8, 8, 4);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        address = new EditText(this);
        address.setSingleLine(true);
        address.setTextColor(0xff172033);
        address.setHint("Search or enter website address");
        address.setTextSize(14);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        bar.addView(address, new LinearLayout.LayoutParams(0, 48, 1));
        Button go = new Button(this);
        go.setText("Go");
        bar.addView(go, new LinearLayout.LayoutParams(-2, 48));
        root.addView(bar);

        LinearLayout controls = new LinearLayout(this);
        controls.setPadding(6, 0, 6, 2);
        Button back = new Button(this); back.setText("‹");
        Button forward = new Button(this); forward.setText("›");
        Button reload = new Button(this); reload.setText("↻");
        controls.addView(back); controls.addView(forward); controls.addView(reload);
        root.addView(controls);

        status = new TextView(this);
        status.setTextColor(0xffd3dbea);
        status.setTextSize(11);
        status.setPadding(10, 5, 10, 5);
        status.setText("JARVIS Browser • local bridge starting");
        root.addView(status);
        TextView tokenLabel = new TextView(this);
        tokenLabel.setTextColor(0xffaebbd0);
        tokenLabel.setTextSize(10);
        tokenLabel.setPadding(10, 2, 10, 2);
        tokenLabel.setText("Private bridge token — copy into ~/jarvis/data/browser/token");
        root.addView(tokenLabel);
        Button copyToken = new Button(this);
        copyToken.setText("Copy JARVIS bridge token");
        copyToken.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("JARVIS Browser token", token));
            updateStatus("Bridge token copied. Keep it private.");
        });
        root.addView(copyToken);

        web = new WebView(this);
        web.setBackgroundColor(0xffffffff);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setDatabaseEnabled(true);
        web.getSettings().setLoadsImagesAutomatically(true);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        web.getSettings().setSupportMultipleWindows(false);
        web.getSettings().setSafeBrowsingEnabled(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                return !( "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                loading = true; updateStatus("Loading " + url); syncAddress(url);
            }
            @Override public void onPageFinished(WebView view, String url) {
                loading = false;
                currentUrl = url == null ? "" : url;
                currentTitle = view.getTitle() == null ? "" : view.getTitle();
                syncAddress(url); updateStatus("Ready • " + url);
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                updateStatus("Blocked an invalid TLS certificate.");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = params.createIntent();
                try { startActivityForResult(intent, FILE_PICKER); }
                catch (Exception error) { fileCallback = null; callback.onReceiveValue(null); return false; }
                return true;
            }
            @Override public void onProgressChanged(WebView view, int progress) {
                if (progress < 100) updateStatus("Loading " + progress + "%");
            }
        });
        web.setDownloadListener((url, userAgent, disposition, mime, length) -> {
            try {
                String filename = android.webkit.URLUtil.guessFileName(url, disposition, mime);
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                request.setTitle(filename);
                request.setDescription("JARVIS Browser download");
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename);
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null) request.addRequestHeader("Cookie", cookie);
                if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);
                ((DownloadManager)getSystemService(DOWNLOAD_SERVICE)).enqueue(request);
                updateStatus("Downloading " + filename);
            } catch (Exception error) { updateStatus("Download failed: " + error.getMessage()); }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        go.setOnClickListener(v -> openUrl(address.getText().toString()));
        address.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_GO) { openUrl(address.getText().toString()); return true; }
            return false;
        });
        back.setOnClickListener(v -> { if (web.canGoBack()) web.goBack(); });
        forward.setOnClickListener(v -> { if (web.canGoForward()) web.goForward(); });
        reload.setOnClickListener(v -> web.reload());
    }

    private void openUrl(String value) {
        String raw = value == null ? "" : value.trim();
        if (raw.isEmpty()) return;
        String target = raw;
        if (!raw.matches("(?i)^https?://.*")) {
            if (raw.contains(" ") || !raw.contains(".")) target = "https://www.google.com/search?q=" + Uri.encode(raw);
            else target = "https://" + raw;
        }
        Uri uri = Uri.parse(target);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null) {
            updateStatus("Only HTTP and HTTPS websites are supported.");
            return;
        }
        web.loadUrl(uri.toString());
    }

    private void syncAddress(String value) { runOnUiThread(() -> { if (address != null) address.setText(value); }); }
    private void updateStatus(String value) { runOnUiThread(() -> { if (status != null) status.setText(value); }); }

    @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_PICKER && fileCallback != null) {
            Uri[] result = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    private void startBridge() {
        if (serverRunning) return;
        serverRunning = true;
        new Thread(() -> {
            try (ServerSocket server = new ServerSocket(PORT, 20, InetAddress.getByName("127.0.0.1"))) {
                while (serverRunning) {
                    Socket socket = server.accept();
                    new Thread(() -> handle(socket), "jarvis-browser-request").start();
                }
            } catch (Exception error) {
                serverRunning = false;
                updateStatus("Local bridge stopped: " + error.getMessage());
            }
        }, "jarvis-browser-http").start();
    }

    private void handle(Socket socket) {
        Socket client = socket;
        try {
            client.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(client.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                respond(client, 400, new JSONObject().put("error", "bad_request"));
                return;
            }
            String method = parts[0];
            String path = parts[1].split("\\\\?", 2)[0];
            int contentLength = 0;
            String auth = "";
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(colon + 1).trim();
                if (key.equals("content-length")) contentLength = Math.min(Integer.parseInt(val), 1024 * 1024);
                if (key.equals("authorization")) auth = val;
            }
            if (!("Bearer " + token).equals(auth)) {
                respond(client, 401, new JSONObject().put("ok", false).put("error", "unauthorized"));
                return;
            }
            byte[] body = readBytes(in, contentLength);
            JSONObject args = body.length == 0 ? new JSONObject() : new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject result = route(method, path, args);
            respond(client, 200, result);
        } catch (Exception error) {
            try {
                respond(client, 500, new JSONObject().put("ok", false)
                        .put("error", String.valueOf(error.getMessage())));
            } catch (Exception ignored) {}
        } finally {
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private JSONObject route(String method, String path, JSONObject a) throws Exception {
        if ("GET".equals(method) && "/v1/status".equals(path)) {
            return new JSONObject().put("ok", true).put("url", currentUrl).put("title", currentTitle)
                    .put("loading", loading).put("bridge", "127.0.0.1:" + PORT);
        }
        if ("POST".equals(method) && "/v1/navigate".equals(path)) {
            String url = a.optString("url", "").trim();
            Uri uri = Uri.parse(url);
            if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
                return new JSONObject().put("ok", false).put("error", "Only HTTP(S) URLs are allowed.");
            runUi(() -> web.loadUrl(uri.toString()), 3000);
            currentUrl = uri.toString();
            return new JSONObject().put("ok", true).put("navigating", url);
        }
        if ("POST".equals(method) && "/v1/back".equals(path)) {
            runUi(() -> { if (web.canGoBack()) web.goBack(); }, 3000);
            return new JSONObject().put("ok", true);
        }
        if ("POST".equals(method) && "/v1/forward".equals(path)) {
            runUi(() -> { if (web.canGoForward()) web.goForward(); }, 3000);
            return new JSONObject().put("ok", true);
        }
        if ("POST".equals(method) && "/v1/reload".equals(path)) {
            runUi(() -> web.reload(), 3000);
            return new JSONObject().put("ok", true);
        }
        if ("GET".equals(method) && "/v1/snapshot".equals(path)) {
            String js = "(()=>{const sel=e=>{if(e.id)return '#'+CSS.escape(e.id);let p=[];while(e&&e.nodeType===1&&p.length<6){let q=e.tagName.toLowerCase();if(e.name)q+='[name=\\\"'+e.name.replace(/\\\"/g,'\\\\\\\"')+'\\\"]';else{let n=1;for(let x=e.previousElementSibling;x;x=x.previousElementSibling)if(x.tagName===e.tagName)n++;q+=':nth-of-type('+n+')'}p.unshift(q);e=e.parentElement}return p.join(' > ')};return {url:location.href,title:document.title,text:(document.body?document.body.innerText:'').slice(0,18000),links:Array.from(document.querySelectorAll('a[href]')).slice(0,120).map(e=>({selector:sel(e),text:(e.innerText||e.getAttribute('aria-label')||'').trim().slice(0,180),href:e.href})),buttons:Array.from(document.querySelectorAll('button,[role=button],input[type=submit]')).slice(0,100).map(e=>({selector:sel(e),text:(e.innerText||e.value||e.getAttribute('aria-label')||'').trim().slice(0,160),disabled:!!e.disabled})),fields:Array.from(document.querySelectorAll('input:not([type=password]),textarea,select')).slice(0,100).map(e=>({selector:sel(e),tag:e.tagName,type:e.type||'',name:e.name||'',placeholder:e.placeholder||'',aria:e.getAttribute('aria-label')||'',value:(e.value||'').slice(0,200)}))}})()";
            return new JSONObject().put("ok", true).put("page", new JSONObject(eval(js, 10000)));
        }
        if ("POST".equals(method) && "/v1/click".equals(path)) {
            String selector = a.optString("selector", "");
            String js = "(function(){const e=document.querySelector(" + JSONObject.quote(selector) + ");if(!e)return {ok:false,error:'selector_not_found'};const s=[e.innerText,e.getAttribute('aria-label'),e.getAttribute('title'),e.getAttribute('href'),e.value].filter(Boolean).join(' ');const risky=/(?:delete|close|terminate|remove)\\s+(?:my\\s+)?account|account.{0,24}(?:delete|close|terminate)/i.test(s);if(risky&&!" + a.optBoolean("confirm_account_deletion", false) + ")return {ok:false,requires_confirmation:true,reason:'Possible account deletion action.'};e.click();return {ok:true,text:(s||'').slice(0,300)}})()";
            return new JSONObject(eval(js, 10000));
        }
        if ("POST".equals(method) && "/v1/type".equals(path)) {
            String selector = a.optString("selector", "");
            String value = a.optString("text", "");
            String js = "(function(){const e=document.querySelector(" + JSONObject.quote(selector) + ");if(!e)return {ok:false,error:'selector_not_found'};if(e.disabled||e.readOnly)return {ok:false,error:'field_not_editable'};const d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');if(d&&d.set)d.set.call(e," + JSONObject.quote(value) + ");else e.value=" + JSONObject.quote(value) + ";e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return {ok:true}})()";
            return new JSONObject(eval(js, 10000));
        }
        if ("POST".equals(method) && "/v1/select".equals(path)) {
            String selector = a.optString("selector", "");
            String value = a.optString("value", "");
            String js = "(function(){const e=document.querySelector(" + JSONObject.quote(selector) + ");if(!e||e.tagName!=='SELECT')return {ok:false,error:'select_not_found'};e.value=" + JSONObject.quote(value) + ";e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return {ok:true}})()";
            return new JSONObject(eval(js, 10000));
        }
        if ("POST".equals(method) && "/v1/press".equals(path)) {
            String key = a.optString("key", "");
            if (key.length() > 24) return new JSONObject().put("ok", false).put("error", "Invalid key.");
            String js = "(function(){const t=document.activeElement||document.body;const k=" + JSONObject.quote(key) + ";const risky=k==='Enter'&&/delete.{0,30}account|account.{0,30}delete/i.test(document.body.innerText||'');if(risky&&!" + a.optBoolean("confirm_account_deletion", false) + ")return {ok:false,requires_confirmation:true,reason:'Possible account deletion flow.'};t.dispatchEvent(new KeyboardEvent('keydown',{key:k,bubbles:true}));t.dispatchEvent(new KeyboardEvent('keyup',{key:k,bubbles:true}));return {ok:true}})()";
            return new JSONObject(eval(js, 10000));
        }
        if ("POST".equals(method) && "/v1/scroll".equals(path)) {
            int x = Math.max(-3000, Math.min(3000, a.optInt("x", 0)));
            int y = Math.max(-5000, Math.min(5000, a.optInt("y", 600)));
            String js = "(()=>{window.scrollBy(" + x + "," + y + ");return {ok:true,x:scrollX,y:scrollY}})()";
            return new JSONObject(eval(js, 10000));
        }
        if ("POST".equals(method) && "/v1/evaluate".equals(path)) {
            String script = a.optString("script", "");
            if (script.isEmpty() || script.length() > 20000) return new JSONObject().put("ok", false).put("error", "Script must be 1–20000 characters.");
            return new JSONObject().put("ok", true).put("value", eval(script, 10000));
        }
        return new JSONObject().put("ok", false).put("error", "Unknown browser endpoint.");
    }

    private String eval(String script, long timeoutMs) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> value = new AtomicReference<>("\"null\"");
        runOnUiThread(() -> web.evaluateJavascript(script, result -> { value.set(result == null ? "null" : result); latch.countDown(); }));
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new Exception("WebView evaluation timed out.");
        String raw = value.get();
        if (raw.startsWith("\"") && raw.endsWith("\"")) {
            try { return new org.json.JSONTokener(raw).nextValue().toString(); }
            catch (Exception ignored) {}
        }
        return raw;
    }

    private void runUi(Runnable action, long timeoutMs) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        runOnUiThread(() -> { try { action.run(); } finally { latch.countDown(); } });
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new Exception("UI action timed out.");
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) { if (c == '\n') break; if (c != '\r') out.write(c); if (out.size() > 8192) throw new Exception("Header too large."); }
        if (c == -1 && out.size() == 0) return null;
        return out.toString(StandardCharsets.UTF_8.name());
    }
    private static byte[] readBytes(InputStream in, int length) throws Exception {
        if (length < 0 || length > 1024 * 1024) throw new Exception("Request body too large.");
        byte[] data = new byte[length]; int offset = 0;
        while (offset < length) { int n = in.read(data, offset, length - offset); if (n < 0) throw new Exception("Incomplete request body."); offset += n; }
        return data;
    }
    private static void respond(Socket socket, int status, JSONObject body) throws Exception {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK" : status == 400 ? "Bad Request" : status == 401 ? "Unauthorized" : "Error";
        OutputStream out = socket.getOutputStream();
        out.write(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(bytes); out.flush();
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
    @Override protected void onDestroy() {
        serverRunning = false;
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
