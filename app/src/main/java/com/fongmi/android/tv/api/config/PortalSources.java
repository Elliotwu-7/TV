package com.fongmi.android.tv.api.config;

import android.util.Log;
import android.util.AtomicFile;
import android.os.Build;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.OkHttp;
import com.fongmi.android.tv.api.Decoder;
import com.github.catvod.utils.Path;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;

/** Startup sync and last-known catalog for Z10 BOX. User-selected sources remain selected. */
public final class PortalSources {

    public static final String HOME = "https://0.12yue.de5.net/";
    public static final String LIVE_HOME = HOME + "#live";
    private static final String[] HOME_MIRRORS = {
            "https://0.wudaozhe.net/",
            "https://0.12yue.de5.net/",
            "https://1.wudaozhe.net/",
            "https://0.cdz.qzz.io/"
    };
    private static final String TAG = "Z10Sources";
    private static final long CATALOG_TTL = TimeUnit.HOURS.toMillis(1);
    private static final Object[] LOCKS = {new Object(), new Object()};
    private static final List<?>[] CATALOGS = new List<?>[2];
    private static final long[] LOADED = new long[2];
    private static final AtomicBoolean REFRESHING = new AtomicBoolean();
    private static JsonObject site;
    private static long siteLoaded;

    private PortalSources() {
    }

    public static boolean isHome(String url) {
        return HOME.equals(url) || LIVE_HOME.equals(url) || HOME.substring(0, HOME.length() - 1).equals(url);
    }

    public static boolean isX86() {
        for (String abi : Build.SUPPORTED_ABIS) if ("x86".equals(abi) || "x86_64".equals(abi)) return true;
        return false;
    }

    public static String vod(Config config, String tag) throws Exception {
        if (shouldMigrateDefaultVod(config)) {
            String bundled = bundledConfig();
            if (!bundled.isEmpty()) {
                String home = config.getHome();
                if (home == null || home.isEmpty() || "量子".equals(home) || "非凡".equals(home) || "暴风".equals(home) || "电影天堂".equals(home) || "爱瓜TV".equals(home) || "采集集合".equals(home) || "旺旺短剧".equals(home) || "js集合".equals(home) || "php集合".equals(home) || "python集合".equals(home)) {
                    config.setHome("360资源");
                }
                SiteApi.clearHomeCache();
                config.json(bundled).save();
                refreshInBackground(config, tag);
                return bundled;
            }
        }
        String cached = cachedConfig(config.getJson());
        if (!cached.isEmpty()) {
            refreshInBackground(config, tag);
            return cached;
        }
        if (isHome(config.getUrl())) {
            String bundled = bundledConfig();
            if (!bundled.isEmpty()) {
                config.json(bundled).save();
                refreshInBackground(config, tag);
                return bundled;
            }
        }
        return loadNetwork(config, tag, true);
    }

    public record SubscriptionSyncResult(int version, int vodCount, int liveCount, boolean updated) {
    }

    public static String getSubscriptionUrl() {
        String custom = Setting.getSubscriptionUrl();
        if (custom != null && !custom.trim().isEmpty()) return normalizeSubscriptionUrl(custom);
        String builtIn = BuildConfig.Z10_SUBSCRIPTION_URL;
        return builtIn == null ? "" : normalizeSubscriptionUrl(builtIn);
    }

    public static boolean hasSubscriptionUrl() {
        return !getSubscriptionUrl().isEmpty();
    }

    public static String normalizeSubscriptionUrl(String raw) {
        if (raw == null) return "";
        String url = raw.trim();
        if (url.isEmpty()) return "";
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;
        url = url.replaceAll("/+$", "");
        if (url.endsWith("/api/sub/vod.json")) url = url.substring(0, url.length() - "/api/sub/vod.json".length());
        else if (url.endsWith("/api/sub/live.json")) url = url.substring(0, url.length() - "/api/sub/live.json".length());
        else if (url.endsWith("/api/sub/manifest.json")) url = url.substring(0, url.length() - "/api/sub/manifest.json".length());
        return url.replaceAll("/+$", "");
    }

    public static void setSubscriptionUrl(String raw) {
        String normalized = normalizeSubscriptionUrl(raw);
        Setting.putSubscriptionUrl(normalized);
        Setting.putSubscriptionVodEtag("");
        Setting.putSubscriptionLiveEtag("");
        Setting.putSubscriptionVodVersion(0);
        Setting.putSubscriptionUpdatedAt(0L);
        if (normalized.isEmpty()) {
            File remoteLive = remoteLiveCache();
            if (remoteLive.isFile()) remoteLive.delete();
        }
    }

    public static String subscriptionSummary() {
        String url = getSubscriptionUrl();
        if (url.isEmpty()) return App.get().getString(R.string.z10_subscription_builtin);
        String host = url.replaceFirst("^https?://", "");
        int ver = Setting.getSubscriptionVodVersion();
        return ver > 0 ? "v" + ver + " · " + host : host;
    }

    public static SubscriptionSyncResult syncSubscriptionNow() throws Exception {
        if (!hasSubscriptionUrl()) {
            int[] counts = refresh();
            return new SubscriptionSyncResult(0, counts[0], counts[1], true);
        }
        Config vodConfig = Config.find(HOME, "Z10 BOX · 默认点播", 0);
        vodConfig.update();
        Config liveConfig = Config.find(LIVE_HOME, "Z10 BOX · 默认直播", 1);
        liveConfig.update();

        int vodCount = syncRemoteVod(vodConfig, TAG, true);
        int liveCount = 0;
        try {
            liveCount = syncRemoteLive(TAG, true);
        } catch (Exception e) {
            Log.w(TAG, "Remote live subscription sync failed", e);
        }
        return new SubscriptionSyncResult(Setting.getSubscriptionVodVersion(), vodCount, liveCount, true);
    }

    private static String remoteVodUrl() {
        return getSubscriptionUrl() + "/api/sub/vod.json";
    }

    private static String remoteLiveUrl() {
        return getSubscriptionUrl() + "/api/sub/live.json";
    }

    private static File remoteLiveCache() {
        return Path.files("z10-remote-live.json");
    }

    private static boolean shouldMigrateDefaultVod(Config config) {
        if (config == null || !isHome(config.getUrl())) return false;
        String json = config.getJson();
        if (json != null && json.contains("\"z10Meta\"")) return false;
        return json == null || json.isEmpty() || !json.contains("ffzy5.tv") || !json.contains("hongniuzy3.com");
    }

    private static String loadNetwork(Config config, String tag, boolean notifyCached) throws Exception {
        if (!isHome(config.getUrl()) && !knownSource(config.getUrl())) {
            String json = Decoder.getJson(UrlUtil.convert(config.getUrl()), tag);
            json = normalize(config.getUrl(), json, tag);
            config.json(json).save();
            return json;
        }
        List<PortalCatalog.Entry> entries = catalog(0, tag, false);
        register(entries, 0);
        Exception failure = null;
        List<PortalCatalog.Entry> candidates = isHome(config.getUrl()) ? entries : entries.stream().filter(item -> item.urls().contains(config.getUrl())).toList();
        if (candidates.isEmpty()) {
            String json = normalize(config.getUrl(), Decoder.getJson(UrlUtil.convert(config.getUrl()), tag), tag);
            config.json(json).save();
            return json;
        }
        for (PortalCatalog.Entry entry : candidates) for (String url : prioritizedUrls(entry.urls())) {
            try {
                String json = normalize(url, Decoder.getJson(url, tag, 6000), tag);
                config.json(json).save();
                return json;
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) throw e;
                failure = e;
                Log.w(TAG, "Source endpoint failed: " + url, e);
                // Mirrors of one list entry normally point to the same JSON and spider.
                // Once that JSON is readable but its root JAR is invalid, move to the next entry.
                if (e.getMessage() != null && e.getMessage().contains("spider JAR")) break;
            }
        }
        String cached = cachedConfig(config.getJson());
        if (!cached.isEmpty()) {
            config.json(cached).save();
            if (notifyCached) Notify.show(R.string.z10_sources_cached);
            return cached;
        }
        throw new IOException("点播源暂不可用，请在设置中切换数据源", failure);
    }

    private static void refreshInBackground(Config config, String tag) {
        if (!REFRESHING.compareAndSet(false, true)) return;
        Task.submit(() -> {
            try {
                if (isHome(config.getUrl())) {
                    if (hasSubscriptionUrl()) {
                        try {
                            int count = syncRemoteVod(config, tag, false);
                            if (count > 0) {
                                App.post(() -> {
                                    if (isHome(VodConfig.getUrl())) VodConfig.load(config, new Callback());
                                });
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "Background remote VOD subscription sync failed", e);
                        }
                        try {
                            int liveCount = syncRemoteLive(tag, false);
                            if (liveCount > 0) {
                                App.post(() -> {
                                    if (isHome(LiveConfig.getUrl())) LiveConfig.get().load();
                                });
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "Background remote Live subscription sync failed", e);
                        }
                    }
                    catalog(0, tag, true);
                } else {
                    loadNetwork(config, tag, false);
                }
            } catch (Throwable e) {
                if (!Thread.currentThread().isInterrupted()) Log.w(TAG, "Background source refresh failed", e);
            } finally {
                REFRESHING.set(false);
            }
        });
    }

    private static int syncRemoteVod(Config config, String tag, boolean force) throws Exception {
        String url = remoteVodUrl();
        Request.Builder builder = new Request.Builder()
                .url(url)
                .tag(tag)
                .header("User-Agent", "Mozilla/5.0 Z10BOX/" + BuildConfig.VERSION_NAME)
                .header("Cache-Control", "no-cache");
        String etag = Setting.getSubscriptionVodEtag();
        if (!force && etag != null && !etag.isEmpty()) builder.header("If-None-Match", etag);
        Call call = OkHttp.client(8000).newCall(builder.build());
        try (Response response = call.execute()) {
            if (response.code() == 304) return 0;
            if (!response.isSuccessful() || response.body() == null) throw new IOException("订阅服务器返回 HTTP " + response.code());
            String raw = response.body().string();
            JsonObject object = JsonParser.parseString(raw).getAsJsonObject();
            JsonArray sites = PortalCatalog.array(object, "sites");
            if (sites.isEmpty()) throw new IOException("远端订阅未包含有效点播源");
            String adapted = isX86() ? adaptForX86(object) : raw;
            JsonObject adaptedObj = JsonParser.parseString(adapted).getAsJsonObject();
            JsonArray adaptedSites = PortalCatalog.array(adaptedObj, "sites");
            if (adaptedSites.isEmpty()) throw new IOException("远端订阅无 x86_64 兼容直连源");

            String defaultHome = "";
            int version = Setting.getSubscriptionVodVersion();
            if (object.has("z10Meta") && object.get("z10Meta").isJsonObject()) {
                JsonObject meta = object.getAsJsonObject("z10Meta");
                defaultHome = PortalCatalog.string(meta, "defaultHome");
                if (meta.has("version") && !meta.get("version").isJsonNull()) {
                    try { version = meta.get("version").getAsInt(); } catch (RuntimeException ignored) {}
                }
            }
            if (defaultHome.isEmpty() && adaptedSites.get(0).isJsonObject()) {
                defaultHome = PortalCatalog.string(adaptedSites.get(0).getAsJsonObject(), "key");
            }

            String currentHome = config.getHome();
            boolean currentExists = false;
            if (currentHome != null && !currentHome.isEmpty()) {
                for (var el : adaptedSites) {
                    if (el.isJsonObject() && currentHome.equals(PortalCatalog.string(el.getAsJsonObject(), "key"))) {
                        currentExists = true;
                        break;
                    }
                }
            }
            if (!currentExists || force || (version > Setting.getSubscriptionVodVersion() && !defaultHome.isEmpty())) {
                if (!defaultHome.isEmpty()) config.setHome(defaultHome);
            }

            SiteApi.clearHomeCache();
            config.json(adapted).save();
            String newEtag = response.header("ETag");
            if (newEtag != null && !newEtag.isEmpty()) Setting.putSubscriptionVodEtag(newEtag);
            Setting.putSubscriptionVodVersion(version);
            Setting.putSubscriptionUpdatedAt(System.currentTimeMillis());
            Log.i(TAG, "Synced remote VOD subscription v" + version + " (" + adaptedSites.size() + " sites, default=" + config.getHome() + ")");
            return adaptedSites.size();
        }
    }

    private static int syncRemoteLive(String tag, boolean force) throws Exception {
        String url = remoteLiveUrl();
        Request.Builder builder = new Request.Builder()
                .url(url)
                .tag(tag)
                .header("User-Agent", "Mozilla/5.0 Z10BOX/" + BuildConfig.VERSION_NAME)
                .header("Cache-Control", "no-cache");
        String etag = Setting.getSubscriptionLiveEtag();
        if (!force && etag != null && !etag.isEmpty()) builder.header("If-None-Match", etag);
        Call call = OkHttp.client(8000).newCall(builder.build());
        try (Response response = call.execute()) {
            if (response.code() == 304) return 0;
            if (!response.isSuccessful() || response.body() == null) throw new IOException("直播订阅返回 HTTP " + response.code());
            String raw = response.body().string();
            JsonObject object = JsonParser.parseString(raw).getAsJsonObject();
            JsonArray lives = PortalCatalog.array(object, "lives");
            if (lives.isEmpty()) return 0;
            saveFile(remoteLiveCache(), object.toString());
            String newEtag = response.header("ETag");
            if (newEtag != null && !newEtag.isEmpty()) Setting.putSubscriptionLiveEtag(newEtag);
            return lives.size();
        }
    }

    private static JsonObject readRemoteLiveCache() {
        File file = remoteLiveCache();
        if (!file.isFile()) return null;
        try {
            String text = new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
            return PortalCatalog.array(obj, "lives").isEmpty() ? null : obj;
        } catch (Exception e) {
            return null;
        }
    }

    private static void saveFile(File target, String text) throws IOException {
        AtomicFile file = new AtomicFile(target);
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (IOException e) {
            file.failWrite(stream);
            throw e;
        }
    }

    private static String bundledConfig() {
        try (InputStream stream = App.get().getAssets().open("z10/bootstrap.json")) {
            return cachedConfig(Path.read(stream));
        } catch (Exception e) {
            Log.w(TAG, "Bundled source config unavailable", e);
            return "";
        }
    }

    private static String normalize(String source, String json, String tag) throws Exception {
        JsonObject object = JsonParser.parseString(json).getAsJsonObject();
        if (PortalCatalog.array(object, "sites").isEmpty() && PortalCatalog.array(object, "urls").isEmpty()) throw new IOException("该线路未返回 TVBox 数据源");
        if (!usableConfig(source, object, tag)) throw new IOException("该线路的 spider JAR 不可用");
        return isX86() ? adaptForX86(object) : json;
    }

    private static String cachedConfig(String json) {
        if (json == null || json.isEmpty()) return "";
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            if (PortalCatalog.array(object, "sites").isEmpty() && PortalCatalog.array(object, "urls").isEmpty()) return "";
            if (isX86() && PortalCatalog.array(object, "urls").isEmpty() && !hasSystemApiSite(object)) return "";
            return isX86() ? adaptForX86(object) : json;
        } catch (Exception e) {
            return "";
        }
    }

    /** Reject a TVBox config whose root spider is an HTML/404 response. */
    private static boolean usableConfig(String source, JsonObject object, String tag) {
        if (isX86()) return !PortalCatalog.array(object, "urls").isEmpty() || hasSystemApiSite(object);
        String spider = PortalCatalog.string(object, "spider");
        if (spider.isEmpty()) return true;
        String jar = spider.split(";md5;", 2)[0].trim();
        if (jar.isEmpty() || jar.startsWith("assets") || jar.startsWith("file")) return true;
        if (!jar.startsWith("http://") && !jar.startsWith("https://")) {
            try {
                jar = PortalCatalog.resolve(source, jar);
            } catch (RuntimeException e) {
                return false;
            }
        }
        Request request = new Request.Builder().url(jar).tag(tag).header("User-Agent", "Mozilla/5.0 Z10BOX/1.0").build();
        Call call = OkHttp.client().newCall(request);
        call.timeout().timeout(10000, TimeUnit.MILLISECONDS);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) return false;
            try (BufferedInputStream input = new BufferedInputStream(response.body().byteStream())) {
                byte[] magic = new byte[4];
                int count = 0;
                while (count < magic.length) {
                    int read = input.read(magic, count, magic.length - count);
                    if (read < 0) break;
                    count += read;
                }
                return count >= 2 && magic[0] == 'P' && magic[1] == 'K';
            }
        } catch (Exception e) {
            Log.w(TAG, "Spider JAR probe failed: " + jar, e);
            return false;
        }
    }

    private static boolean hasSystemApiSite(JsonObject object) {
        for (var element : PortalCatalog.array(object, "sites")) {
            if (!element.isJsonObject()) continue;
            if (siteType(element.getAsJsonObject()) != 3) return true;
        }
        return false;
    }

    private static String adaptForX86(JsonObject object) {
        JsonObject adapted = object.deepCopy();
        adapted.remove("spider");
        var sites = new com.google.gson.JsonArray();
        for (var element : PortalCatalog.array(object, "sites")) {
            if (!element.isJsonObject()) continue;
            if (siteType(element.getAsJsonObject()) != 3) sites.add(element);
        }
        adapted.add("sites", sites);
        return adapted.toString();
    }

    private static int siteType(JsonObject site) {
        try {
            return site.has("type") && !site.get("type").isJsonNull() ? site.get("type").getAsInt() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static JsonObject live(String tag) throws Exception {
        if (hasSubscriptionUrl()) {
            JsonObject cached = readRemoteLiveCache();
            if (cached != null) return cached;
            try {
                syncRemoteLive(tag, false);
                cached = readRemoteLiveCache();
                if (cached != null) return cached;
            } catch (Exception e) {
                Log.w(TAG, "Remote live subscription unavailable, falling back to portal live list", e);
            }
        }
        List<PortalCatalog.Entry> entries = catalog(1, tag, false);
        register(entries, 1);
        JsonArray lives = new JsonArray();
        for (PortalCatalog.Entry entry : entries) {
            JsonObject item = new JsonObject();
            item.addProperty("name", entry.name());
            item.addProperty("type", 0);
            item.addProperty("url", entry.url());
            if (!entry.ua().isEmpty()) item.addProperty("ua", entry.ua());
            lives.add(item);
        }
        JsonObject result = new JsonObject();
        result.add("lives", lives);
        return result;
    }

    public static int[] refresh() throws Exception {
        if (hasSubscriptionUrl()) {
            SubscriptionSyncResult res = syncSubscriptionNow();
            return new int[]{res.vodCount(), res.liveCount()};
        }
        synchronized (PortalSources.class) {
            site = null;
        }
        List<PortalCatalog.Entry> vod = catalog(0, TAG, true);
        List<PortalCatalog.Entry> live = catalog(1, TAG, true);
        register(vod, 0);
        register(live, 1);
        return new int[]{vod.size(), live.size()};
    }

    private static void register(List<PortalCatalog.Entry> entries, int type) {
        // Inserting a new source never updates its selection timestamp.
        for (PortalCatalog.Entry entry : entries) Config.find(entry.url(), entry.name(), type).save();
    }

    @SuppressWarnings("unchecked")
    private static List<PortalCatalog.Entry> catalog(int type, String tag, boolean force) throws Exception {
        synchronized (LOCKS[type]) {
            if (!force && CATALOGS[type] != null && System.currentTimeMillis() - LOADED[type] < CATALOG_TTL) return (List<PortalCatalog.Entry>) CATALOGS[type];
            List<PortalCatalog.Entry> entries;
            try {
                JsonObject config = site(tag);
                JsonObject files = config.has("sourceFiles") && config.get("sourceFiles").isJsonObject() ? config.getAsJsonObject("sourceFiles") : new JsonObject();
                String path = PortalCatalog.string(files, type == 0 ? "list" : "live");
                if (path.isEmpty()) path = type == 0 ? "list.txt" : "livelist.txt";
                String text = fetchFromMirrors(path, tag);
                JsonArray custom = new JsonArray();
                if (type == 0) {
                    if (config.has("customApis") && config.get("customApis").isJsonArray()) custom = config.getAsJsonArray("customApis");
                    else if (!PortalCatalog.string(config, "customApis").isEmpty()) {
                        try {
                            custom = JsonParser.parseString(fetchFromMirrors(PortalCatalog.string(config, "customApis"), tag)).getAsJsonArray();
                        } catch (Exception e) {
                            if (Thread.currentThread().isInterrupted()) throw e;
                            Log.w(TAG, "Optional custom source list unavailable", e);
                        }
                    }
                }
                entries = PortalCatalog.parse(config, text, custom, type == 1, HOME);
                try {
                    save(type, PortalCatalog.encode(entries).toString());
                } catch (IOException e) {
                    Log.w(TAG, "Unable to save source catalog", e);
                }
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) throw e;
                Log.w(TAG, "Using local source catalog", e);
                entries = fallback(type);
                if (force) throw new IOException("网站暂不可用，已保留上次源清单", e);
            }
            CATALOGS[type] = entries;
            LOADED[type] = System.currentTimeMillis();
            return entries;
        }
    }

    private static synchronized JsonObject site(String tag) throws Exception {
        if (site != null && System.currentTimeMillis() - siteLoaded < CATALOG_TTL) return site;
        JsonObject object = JsonParser.parseString(fetchFromMirrors("config.json", tag)).getAsJsonObject();
        if (!object.has("sourceFiles")) throw new IOException("网站配置格式无效");
        siteLoaded = System.currentTimeMillis();
        return site = object;
    }

    private static List<String> prioritizedUrls(List<String> urls) {
        java.util.ArrayList<String> sorted = new java.util.ArrayList<>(urls);
        sorted.sort(java.util.Comparator.comparingInt(url -> {
            if (url.startsWith("https://0.wudaozhe.net/")) return 0;
            if (url.startsWith("https://1.wudaozhe.net/")) return 1;
            if (url.startsWith("https://0.12yue.de5.net/")) return 2;
            if (url.startsWith("https://0.cdz.qzz.io/")) return 3;
            return 4;
        }));
        return sorted;
    }

    private static String fetchFromMirrors(String path, String tag) throws IOException {
        IOException last = null;
        for (String mirror : HOME_MIRRORS) {
            try {
                return fetch(PortalCatalog.resolve(mirror, path), tag);
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("网站暂不可用");
    }

    private static String fetch(String url, String tag) throws IOException {
        Request request = new Request.Builder().url(url).tag(tag).header("User-Agent", "Mozilla/5.0 Z10BOX/1.0").header("Referer", HOME).header("Cache-Control", "no-cache").build();
        Call call = OkHttp.client().newCall(request);
        call.timeout().timeout(6, TimeUnit.SECONDS);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("HTTP " + response.code());
            String text = response.body().string();
            if (text.trim().startsWith("<")) throw new IOException("网站返回了 HTML 页面");
            return text;
        }
    }

    private static List<PortalCatalog.Entry> fallback(int type) throws IOException {
        File file = cache(type);
        if (file.isFile()) {
            try {
                return PortalCatalog.decode(new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8));
            } catch (RuntimeException | IOException e) {
                Log.w(TAG, "Invalid cached catalog", e);
            }
        }
        try (InputStream stream = App.get().getAssets().open("z10/" + (type == 0 ? "vod" : "live") + ".json")) {
            return PortalCatalog.decode(Path.read(stream));
        }
    }

    private static File cache(int type) {
        return Path.files("z10-sources-" + type + ".json");
    }

    @SuppressWarnings("unchecked")
    private static boolean knownSource(String url) throws IOException {
        synchronized (LOCKS[0]) {
            List<PortalCatalog.Entry> entries = CATALOGS[0] == null ? fallback(0) : (List<PortalCatalog.Entry>) CATALOGS[0];
            return entries.stream().anyMatch(entry -> entry.urls().contains(url));
        }
    }

    private static void save(int type, String text) throws IOException {
        AtomicFile file = new AtomicFile(cache(type));
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (IOException e) {
            file.failWrite(stream);
            throw e;
        }
    }
}
