package be.nova.face;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.ArrayList;
import java.util.List;

/** The panel that the laptop sends during a call: a soundboard and overlays. The page comes from the paired laptop (panel.ratel) and loads nothing from the internet. */
@SuppressLint({"ViewConstructor", "SetJavaScriptEnabled"})
final class Panel extends WebView {
    interface Owner { void tap(String json); }      // from another thread
    private final List<String> later = new ArrayList<>(); private boolean ready;

    Panel(Context c, Owner owner) {
        super(c); setBackgroundColor(Color.BLACK); WebSettings s = getSettings(); s.setJavaScriptEnabled(true); s.setBlockNetworkLoads(true); s.setAllowFileAccess(false); s.setAllowContentAccess(false);
        addJavascriptInterface(new Object() { @JavascriptInterface public void tap(String json) { if (json != null && json.length() < 2000) owner.tap(json); } }, "nova");
        setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
            @Override public void onPageFinished(WebView v, String url) { ready = true; for (String js : later) evaluateJavascript(js, null); later.clear(); }
        });
    }
    void page(String html) { ready = false; later.clear(); loadDataWithBaseURL(null, html, "text/html", "utf-8", null); }
    void run(String js) { if (ready) evaluateJavascript(js, null); else later.add(js); }
}
