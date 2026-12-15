package com.fongmi.android.tv.ui.custom;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.DialogInterface;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.api.config.RuleConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.impl.ParseCallback;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.dialog.WebDialog;
import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Util;
import com.google.common.net.HttpHeaders;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

public class CustomWebView extends WebView implements DialogInterface.OnDismissListener {

    private static final String TAG = CustomWebView.class.getSimpleName();

    private static final Pattern PLAYER = Pattern.compile("player.*https?://");
    static final String BLANK = "about:blank";
    static final int MAX_CHILDREN = 2;
    private static final int MAX_URLS = 5;

    private final AtomicReference<ParseCallback> callbackRef = new AtomicReference<>();
    private final LifecycleGuard lifecycle = new LifecycleGuard();
    private LinkedHashSet<String> urls;
    private WebResourceResponse empty;
    private WebDialog dialog;
    private Runnable timer;
    private boolean detect;
    private String click;
    private String from;
    private String key;
    private String url;

    public static CustomWebView create(@NonNull Context context) {
        return new CustomWebView(context);
    }

    private CustomWebView(@NonNull Context context) {
        super(context);
        initSettings();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void initSettings() {
        timer = () -> stop(true);
        urls = new LinkedHashSet<>();
        empty = new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes()));
        WebSettings setting = getSettings();
        setting.setSupportZoom(true);
        setting.setUseWideViewPort(true);
        setting.setDatabaseEnabled(true);
        setting.setDomStorageEnabled(true);
        setting.setJavaScriptEnabled(true);
        setting.setBuiltInZoomControls(true);
        setting.setDisplayZoomControls(false);
        setting.setLoadWithOverviewMode(true);
        setting.setUserAgentString(Setting.getUa());
        setting.setMediaPlaybackRequiresUserGesture(false);
        setting.setJavaScriptCanOpenWindowsAutomatically(false);
        setting.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        setWebViewClient(webViewClient());
    }

    public CustomWebView start(String key, String from, Map<String, String> headers, String url, String click, ParseCallback callback, boolean detect) {
        if (lifecycle.isStopped()) return this;
        SpiderDebug.log(TAG, "key=%s, from=%s, click=%s, url=%s, headers=%s", key, from, click, url, headers);
        App.post(timer, Constant.TIMEOUT_PARSE_WEB);
        callbackRef.set(callback);
        this.detect = detect;
        this.click = click;
        this.from = from;
        this.key = key;
        this.url = url;
        start(headers);
        return this;
    }

    private void start(Map<String, String> headers) {
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true);
        checkHeader(url, headers);
        loadUrl(url, headers);
    }

    private void checkHeader(String url, Map<String, String> headers) {
        for (String key : headers.keySet()) {
            if (HttpHeaders.USER_AGENT.equalsIgnoreCase(key)) getSettings().setUserAgentString(headers.get(key));
            else if (HttpHeaders.COOKIE.equalsIgnoreCase(key)) CookieManager.getInstance().setCookie(url, headers.get(key));
        }
    }

    private WebViewClient webViewClient() {
        return new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (lifecycle.isStopped()) return empty;
                String url = request.getUrl().toString();
                String host = request.getUrl().getHost();
                if (TextUtils.isEmpty(host) || isAd(host)) return empty;
                Map<String, String> headers = request.getRequestHeaders();
                if (url.contains("/cdn-cgi/challenge-platform/")) App.post(() -> showDialog());
                if (detect && PLAYER.matcher(url).find() && addUrl(url)) onParseAdd(headers, url);
                else if (isVideoFormat(url)) onParseSuccess(headers, url);
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (lifecycle.isStopped() || BLANK.equals(url)) return;
                evaluate(getScript(url), 0);
            }

            @Override
            @SuppressLint("WebViewClientOnReceivedSslError")
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.proceed();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }
        };
    }

    private boolean addUrl(String url) {
        if (urls.size() > MAX_URLS) urls.clear();
        return urls.add(url);
    }

    private void showDialog() {
        if (lifecycle.isStopped() || dialog != null || App.activity() == null) return;
        detachFromParent();
        dialog = WebDialog.create(this).show();
        App.removeCallbacks(timer);
    }

    private void detachFromParent() {
        ViewParent parent = getParent();
        if (parent instanceof ViewGroup group) group.removeView(this);
    }

    private void hideDialog() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    @Override
    public void onDismiss(DialogInterface dialog) {
        stop(true);
    }

    private List<String> getScript(String url) {
        List<String> script = new ArrayList<>(Sniffer.getScript(Uri.parse(url)));
        if (TextUtils.isEmpty(click) || script.contains(click)) return script;
        script.add(0, click);
        return script;
    }

    private void evaluate(List<String> script, int index) {
        if (lifecycle.isStopped() || index >= script.size()) return;
        String js = script.get(index);
        if (TextUtils.isEmpty(js)) {
            evaluate(script, index + 1);
        } else {
            evaluateJavascript(js, value -> evaluate(script, index + 1));
        }
    }

    private boolean isAd(String host) {
        for (String ad : RuleConfig.get().getAds()) if (Util.containOrMatch(host, ad)) return true;
        return false;
    }

    private boolean isVideoFormat(String url) {
        try {
            if (!detect && url.equals(this.url)) return false;
            Spider spider = VodConfig.get().getSite(key).spider();
            if (spider.manualVideoCheck()) return spider.isVideoFormat(url);
            return Sniffer.isVideoFormat(url);
        } catch (Exception ignored) {
            return Sniffer.isVideoFormat(url);
        }
    }

    private void onParseAdd(Map<String, String> headers, String url) {
        if (lifecycle.isStopped() || callbackRef.get() == null) return;
        App.post(() -> {
            if (!lifecycle.canAddChild()) return;
            ParseCallback cb = callbackRef.get();
            if (cb == null) return;
            CustomWebView child = CustomWebView.create(App.get()).start(key, from, headers, url, click, cb, false);
            if (!lifecycle.addChild(() -> child.stop(false))) child.stop(false);
        });
    }

    private void onParseSuccess(Map<String, String> headers, String url) {
        if (lifecycle.isStopped()) return;
        ParseCallback cb = callbackRef.getAndSet(null);
        if (cb != null) cb.onParseSuccess(headers, url, from);
        App.post(() -> stop(false));
    }

    public void stop(boolean error) {
        if (!lifecycle.markStopping()) return;
        ParseCallback cb = error ? callbackRef.getAndSet(null) : null;
        if (!error) callbackRef.set(null);
        Runnable teardown = () -> {
            lifecycle.teardown(webViewOps());
            Log.i(TAG, "WebView stopped and destroyed (error=" + error + ")");
            if (cb != null) cb.onParseError();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) teardown.run();
        else App.post(teardown);
    }

    @Override
    public void destroy() {
        lifecycle.markDestroy(super::destroy);
    }

    private WebViewOps webViewOps() {
        return new WebViewOps() {
            @Override
            public void removeCallbacks() {
                App.removeCallbacks(timer);
            }

            @Override
            public void hideDialog() {
                CustomWebView.this.hideDialog();
            }

            @Override
            public void detachFromParent() {
                CustomWebView.this.detachFromParent();
            }

            @Override
            public void clearClient() {
                setWebViewClient(new WebViewClient());
            }

            @Override
            public void stopLoading() {
                CustomWebView.this.stopLoading();
            }

            @Override
            public void loadBlank(String blankUrl) {
                loadUrl(blankUrl);
            }

            @Override
            public void clearHistory() {
                CustomWebView.this.clearHistory();
            }

            @Override
            public void removeAllViews() {
                CustomWebView.this.removeAllViews();
            }

            @Override
            public void pauseWebView() {
                onPause();
            }

            @Override
            public void destroyWebView() {
                destroy();
            }
        };
    }

    interface WebViewOps {
        void removeCallbacks();

        void hideDialog();

        void detachFromParent();

        void clearClient();

        void stopLoading();

        void loadBlank(String blankUrl);

        void clearHistory();

        void removeAllViews();

        void pauseWebView();

        void destroyWebView();
    }

    static final class LifecycleGuard {

        private final AtomicBoolean stopped = new AtomicBoolean();
        private final List<Runnable> childTeardowns = new ArrayList<>();
        private boolean tornDown;
        private boolean destroyed;

        boolean isStopped() {
            return stopped.get();
        }

        boolean isDestroyed() {
            return destroyed;
        }

        boolean markStopping() {
            return stopped.compareAndSet(false, true);
        }

        boolean canAddChild() {
            return !stopped.get() && childTeardowns.size() < MAX_CHILDREN;
        }

        boolean addChild(Runnable childTeardown) {
            if (!canAddChild()) return false;
            childTeardowns.add(childTeardown);
            return true;
        }

        void teardown(WebViewOps ops) {
            if (tornDown) return;
            tornDown = true;
            stopped.set(true);
            List<Runnable> snapshot = new ArrayList<>(childTeardowns);
            childTeardowns.clear();
            for (Runnable child : snapshot) child.run();
            ops.removeCallbacks();
            ops.hideDialog();
            ops.detachFromParent();
            ops.clearClient();
            ops.stopLoading();
            ops.loadBlank(BLANK);
            ops.clearHistory();
            ops.removeAllViews();
            ops.pauseWebView();
            ops.destroyWebView();
        }

        void markDestroy(Runnable superDestroy) {
            if (destroyed) return;
            destroyed = true;
            superDestroy.run();
        }
    }
}
