package com.rustcar.launcher;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Google Maps (the embedded web map, see assets/map.html) shown inside the Page 2 map card.
 * The WebView is created on the first visit to the page, paused whenever it is out of sight,
 * and dropped when memory runs low, so Page 1 alone never pays for it.
 */
final class MapPane extends FrameLayout {

    interface LocationSource {
        /** {latitude, longitude}, or null before the first GPS fix. */
        double[] lastFix();
    }

    private static final long RETRY_MS = 15000L;
    private static final double DEFAULT_LAT = 13.7563, DEFAULT_LON = 100.5018; // Bangkok, until a GPS fix

    private final FrameLayout card;
    private final TextView message;
    private final TurnBanner turnBanner;
    private final LocationSource location;
    private final Runnable openMapApp;
    private WebView web;
    private boolean pageFailed;
    private boolean running;
    private boolean activityResumed;
    private boolean onScreen;
    private boolean pageReady;
    private double sentLat, sentLon;
    private float sentDeg;
    private float radius;

    private final Runnable retryRunnable = this::load;

    MapPane(Context context, LocationSource location, Runnable openMapApp) {
        super(context);
        this.openMapApp = openMapApp;
        this.location = location;
        card = new FrameLayout(context);
        card.setBackgroundColor(0xFF14181E);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        message = new TextView(context);
        message.setTextColor(0xD0D2DCE6);
        message.setGravity(Gravity.CENTER);
        message.setOnClickListener(v -> {
            if (pageFailed || web == null) load();
        });
        card.addView(message, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        turnBanner = new TurnBanner(context);
        turnBanner.setOnClickListener(v -> openMapApp.run());
        card.addView(turnBanner);
        card.setVisibility(INVISIBLE);
        addView(card);
    }

    /** Places the pane over the page viewport and the map card inside it (window pixels). */
    void setGeometry(float vx, float vy, float vw, float vh, float cx, float cy, float cw, float ch, float cornerRadius) {
        LayoutParams host = new LayoutParams(Math.round(vw), Math.round(vh));
        host.leftMargin = Math.round(vx);
        host.topMargin = Math.round(vy);
        host.gravity = Gravity.TOP | Gravity.LEFT;
        setLayoutParams(host);
        LayoutParams inner = new LayoutParams(Math.round(cw), Math.round(ch));
        inner.leftMargin = Math.round(cx - vx);
        inner.topMargin = Math.round(cy - vy);
        inner.gravity = Gravity.TOP | Gravity.LEFT;
        card.setLayoutParams(inner);
        radius = cornerRadius;
        card.invalidateOutline();
        message.setTextSize(TypedValue.COMPLEX_UNIT_PX, ch * 0.036f);
        turnBanner.setCardSize(Math.round(cw), Math.round(ch), cornerRadius);
    }

    /** Main thread. Shows the next turn over the map, or hides it when {@code info} is null. */
    void setNavigation(CarNotificationListener.NavigationInfo info) {
        turnBanner.show(info);
    }

    /**
     * @param visible the page is at least partly on screen with nothing covering it
     * @param offset  horizontal page offset in pixels while swiping
     * @param bearing travel direction in degrees
     * @param settled the page has stopped moving, so loading will not make the swipe stutter
     */
    void update(boolean visible, float offset, boolean settled, float bearing) {
        int vis = visible ? VISIBLE : INVISIBLE;
        if (card.getVisibility() != vis) card.setVisibility(vis);
        card.setTranslationX(offset);
        onScreen = visible;
        if (visible && settled && web == null && !pageFailed && activityResumed) load();
        updateRunning();
        if (running) sendFix(bearing);
    }

    private void sendFix(float bearing) {
        double[] fix = location.lastFix();
        if (!pageReady || fix == null) return;
        if (fix[0] == sentLat && fix[1] == sentLon && bearing == sentDeg) return;
        sentLat = fix[0];
        sentLon = fix[1];
        sentDeg = bearing;
        web.evaluateJavascript(String.format(Locale.US, "setFix(%.6f,%.6f,%.0f)", sentLat, sentLon, sentDeg), null);
    }

    void onActivityResumed(boolean resumed) {
        activityResumed = resumed;
        updateRunning();
    }

    private void updateRunning() {
        boolean run = onScreen && activityResumed;
        if (run == running) return;
        running = run;
        if (web != null) {
            if (run) web.onResume();
            else web.onPause();
        }
        removeCallbacks(retryRunnable);
        if (run && pageFailed) postDelayed(retryRunnable, 500L);
    }

    void onTrimMemory(int level) {
        ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
        boolean lowRam = am != null && am.isLowRamDevice();
        int limit = lowRam ? ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN : ComponentCallbacks2.TRIM_MEMORY_BACKGROUND;
        if (!running && (level >= limit || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)) release();
    }

    void release() {
        removeCallbacks(retryRunnable);
        if (web != null) {
            card.removeView(web);
            web.destroy();
            web = null;
        }
        pageReady = false;
        pageFailed = false;
    }

    private void load() {
        removeCallbacks(retryRunnable);
        pageFailed = false;
        message.setText("กำลังโหลดแผนที่…");
        if (web == null) {
            try {
                web = createWebView();
            } catch (Throwable t) { // no usable WebView package on this head unit
                web = null;
                pageFailed = true;
                message.setText("จอนี้ไม่มี WebView จึงแสดงแผนที่ไม่ได้\nใช้ปุ่มเปิดแผนที่แทน");
                return;
            }
            card.addView(web, 1, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        web.setVisibility(INVISIBLE);
        pageReady = false;
        sentLat = sentLon = 0;
        try {
            web.loadDataWithBaseURL("https://launcher.invalid/", readMapPage(), "text/html", "utf-8", null);
        } catch (IOException e) {
            showFailure();
        }
    }

    private String readMapPage() throws IOException {
        try (InputStream in = getContext().getAssets().open("map.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private void loadFirstMap() {
        double[] fix = location.lastFix();
        web.evaluateJavascript(String.format(Locale.US, "load(%.6f,%.6f)",
                fix != null ? fix[0] : DEFAULT_LAT, fix != null ? fix[1] : DEFAULT_LON), null);
    }

    private void showFailure() {
        pageFailed = true;
        if (web != null) web.setVisibility(INVISIBLE);
        message.setText("โหลดแผนที่ไม่ได้ ตรวจอินเทอร์เน็ต\nแตะเพื่อลองใหม่");
        removeCallbacks(retryRunnable);
        if (running) postDelayed(retryRunnable, RETRY_MS);
    }

    private static boolean isGoogleMapsHost(Uri uri) {
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme()) || host == null || host.startsWith("accounts.")) return false;
        return host.equals("google.com") || host.endsWith(".google.com") || host.endsWith(".google.co.th");
    }

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    private WebView createWebView() {
        WebView w = new WebView(getContext());
        w.setBackgroundColor(Color.TRANSPARENT);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(false); // the app sends the position itself
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        w.setOnTouchListener((v, event) -> {
            // The map moves with two fingers and reacts to taps; a one-finger swipe leaves it alone
            boolean tap = event.getActionMasked() == MotionEvent.ACTION_UP
                    && event.getEventTime() - event.getDownTime() < 300;
            if (pageReady && (tap || event.getPointerCount() > 1)) w.evaluateJavascript("touched()", null);
            return false;
        });
        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return !isGoogleMapsHost(request.getUrl());
                // "Open in Maps" would replace the card with a website: open the map app instead
                if (request.hasGesture() && isGoogleMapsHost(request.getUrl())
                        && String.valueOf(request.getUrl().getPath()).startsWith("/maps")) {
                    openMapApp.run();
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (view != web || pageReady || pageFailed) return;
                pageReady = true;
                view.setVisibility(VISIBLE);
                loadFirstMap();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (view != web || !request.getUrl().toString().contains("output=embed")) return;
                view.evaluateJavascript("loadFailed()", stillShowing -> {
                    if (view == web && !"true".equals(stillShowing)) showFailure();
                });
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // Android killed the map's process (usually low memory): keep the launcher alive
                if (view == web) {
                    release();
                    showFailure();
                }
                return true;
            }
        });
        return w;
    }
}
