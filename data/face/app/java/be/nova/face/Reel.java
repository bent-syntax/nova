package be.nova.face;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

/** The little phone that Nova holds: a web page with one video in it, always without sound. It only ever opens the video sites below, and tells the laptop what the page says about each video. */
@SuppressLint({"SetJavaScriptEnabled", "ViewConstructor"})
final class Reel extends FrameLayout {
    interface Owner { void seen(String json); }
    static final String DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";
    private final Owner owner; private final View thumb; private WebView web; private String script = ""; private boolean out;

    Reel(Context c, Owner o) {
        super(c); owner = o; setClipChildren(false);
        GradientDrawable frame = new GradientDrawable(); frame.setColor(0xFF0B0C0D); frame.setCornerRadius(px(26)); frame.setStroke(px(3), 0xFF8D9093); setBackground(frame);
        thumb = new View(c); GradientDrawable t = new GradientDrawable(); t.setColor(0xFFEEF8FB); t.setCornerRadius(px(20)); thumb.setBackground(t); thumb.setRotation(28);
        LayoutParams at = new LayoutParams(px(30), px(78), android.view.Gravity.BOTTOM | android.view.Gravity.START); at.setMargins(px(-14), 0, 0, px(34)); addView(thumb, at); setVisibility(GONE);
    }
    private int px(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    static boolean allowed(String url) {
        Uri u = Uri.parse(url == null ? "" : url); String h = u.getHost(); if (h == null || !"https".equals(u.getScheme())) return false;
        for (String s : new String[]{"tiktok.com", "youtube-nocookie.com"}) if (h.equals(s) || h.endsWith("." + s)) return true; return false;
    }
    private void make() {
        web = new WebView(getContext()); web.setBackgroundColor(Color.BLACK); WebSettings s = web.getSettings(); s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false); s.setAllowContentAccess(false); s.setGeolocationEnabled(false); s.setUserAgentString(DESKTOP); CookieManager.getInstance().setAcceptCookie(true);
        web.addJavascriptInterface(new Object() { @JavascriptInterface public void seen(String json) { if (json != null && json.length() < 60000) owner.seen(json); } }, "nova");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return r.isForMainFrame() && !allowed(r.getUrl().toString()); }   // also refuses links that want to open the TikTok app
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap i) { v.evaluateJavascript(script, null); }
            @Override public void onPageFinished(WebView v, String url) { v.evaluateJavascript(script, null); }
        });
        web.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), px(20)); } }); web.setClipToOutline(true);
        LayoutParams in = new LayoutParams(-1, -1); int m = px(7); in.setMargins(m, m, m, m); addView(web, 0, in);
    }
    void open(String url, String js) { if (!allowed(url)) return; if (web == null) make(); script = js; web.loadUrl(url); }
    void run(String js) { if (web != null) web.evaluateJavascript(js, null); }
    /** In the hand, or put away. Put away it also stops playing. */
    void hold(boolean in) {
        if (in == out) return; out = in; animate().cancel(); float low = ((ViewGroup) getParent()).getHeight();
        if (in) { setVisibility(VISIBLE); if (web != null) { web.onResume(); run("window.novaPlay&&novaPlay(true)"); } setTranslationY(low); setRotation(14); animate().translationY(0).rotation(3).setDuration(650).setInterpolator(new OvershootInterpolator(1.1f)).withEndAction(null); }
        else animate().translationY(low).rotation(14).setDuration(450).setInterpolator(new android.view.animation.AccelerateInterpolator()).withEndAction(() -> { setVisibility(GONE); if (web != null) web.onPause(); }); if (!in) run("window.novaPlay&&novaPlay(false)");
    }
    boolean held() { return out; }
    boolean loaded() { return web != null; }
    /** A big, ordinary page to sign in on. The laptop hears nothing of it: the script that tells what is on the page is not in it. */
    View signIn() { close(); script = ""; make(); removeView(web); web.setClipToOutline(false); web.removeJavascriptInterface("nova"); web.loadUrl("https://www.tiktok.com/login"); return web; }
    void swipe() { run("window.novaNext&&novaNext()"); thumb.animate().cancel(); thumb.setTranslationY(0); thumb.animate().translationY(-px(70)).rotation(8).setDuration(170).withEndAction(() -> thumb.animate().translationY(0).rotation(28).setDuration(260)); }
    void close() { if (web != null) { if (web.getParent() != null) ((ViewGroup) web.getParent()).removeView(web); web.destroy(); web = null; } }
}
