package com.fongmi.android.tv.api;

import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.collection.ArrayMap;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.PortalSources;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.SensitiveContent;
import com.fongmi.android.tv.utils.Sniffer;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Util;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.Request;
import okhttp3.Response;

public class SiteApi {

    public static final String PUSH = "push_agent";
    private static final String TAG = "Z10SiteApi";
    private static final long HOME_CACHE_TTL = TimeUnit.MINUTES.toMillis(10);
    private static final long HOME_REFRESH_TIMEOUT_MS = 8000L;
    private static final long HOME_FAILOVER_TIMEOUT_MS = 6000L;
    private static final Map<String, String> HOME_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> HOME_LOADED = new ConcurrentHashMap<>();
    private static final Set<String> HOME_REFRESHING = ConcurrentHashMap.newKeySet();
    private static final Set<String> HOME_FAILOVER_TRIED = ConcurrentHashMap.newKeySet();

    public static void clearHomeCache() {
        HOME_CACHE.clear();
        HOME_LOADED.clear();
        HOME_FAILOVER_TRIED.clear();
        File dir = Path.cache();
        File[] files = dir.listFiles((d, name) -> name.startsWith("z10-home-") && name.endsWith(".json"));
        if (files != null) for (File file : files) file.delete();
    }

    public static String call(@NonNull Site site, @NonNull ArrayMap<String, String> params) throws IOException {
        if (!site.getExt().isEmpty()) params.put("extend", site.getExt());
        Call call = site.getExt().length() <= 1000 ? OkHttp.newCall(site.getApi(), site.getHeader(), params) : OkHttp.newCall(site.getApi(), site.getHeader(), OkHttp.toBody(params));
        try (Response response = call.execute()) {
            return response.body().string();
        }
    }

    private static boolean isSpider(@NonNull Site site) {
        return site.getType() == 3;
    }

    private static String ac(int type) {
        return type == 0 ? "videolist" : "detail";
    }

    @NonNull
    public static Result homeContent(@NonNull Site site) throws Exception {
        String cacheKey = homeCacheKey(site);
        Result cached = parseHomeCache(cacheKey, HOME_CACHE.get(cacheKey));
        if (cached == null) cached = readHomeCache(cacheKey);
        if (cached == null) cached = readBundledHome(site);
        if (cached != null) {
            refreshHomeInBackground(site, cacheKey);
            return cached;
        }
        try {
            Result result = fetchHomeContent(site, 0L);
            if (result.getTypes().isEmpty() && result.getList().isEmpty()) {
                Result fallback = failoverHome(site);
                if (fallback != null) return fallback;
            }
            saveHomeCache(cacheKey, result);
            return result;
        } catch (Exception e) {
            Result fallback = failoverHome(site);
            if (fallback != null) return fallback;
            throw e;
        }
    }

    private static Result fetchHomeContent(@NonNull Site site, long timeoutMs) throws Exception {
        if (isSpider(site)) {
            Spider spider = site.recent().spider();
            boolean crash = Prefers.getBoolean("crash");
            String home = crash ? "" : spider.homeContent(true);
            String video = crash ? "" : spider.homeVideoContent();
            Prefers.put("crash", false);
            SpiderDebug.log("home", home);
            SpiderDebug.log("homeVideo", video);
            Result result = Result.fromJson(home);
            List<Vod> list = Result.fromJson(video).getList();
            if (!list.isEmpty()) result.setList(list);
            setTypes(site, result);
            return result;
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("filter", "true");
            String homeContent = call(site.fetchExt(), params);
            SpiderDebug.log("home", homeContent);
            Result result = Result.fromJson(homeContent);
            setTypes(site, result);
            return result;
        } else {
            Call call = timeoutMs > 0
                    ? OkHttp.client(timeoutMs).newCall(new Request.Builder().url(site.getApi()).headers(Headers.of(site.getHeader())).build())
                    : OkHttp.newCall(site.getApi(), site.getHeader());
            try (Response response = call.execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("HTTP " + response.code());
                String homeContent = response.body().string();
                SpiderDebug.log("home", homeContent);
                Result result = Result.fromType(site.getType(), homeContent);
                fetchPic(site, result, timeoutMs);
                setTypes(site, result);
                return result;
            }
        }
    }

    private static String homeCacheKey(@NonNull Site site) {
        String header = App.gson().toJson(new TreeMap<>(site.getHeader()));
        return site.getKey() + "|" + site.getType() + "|" + site.getApi() + "|" + site.getExt() + "|" + site.getJar() + "|" + header;
    }

    private static Result readHomeCache(String key) {
        File file = Path.cache("z10-home-" + Util.md5(key) + ".json");
        String value = Path.read(file);
        Result result = parseHomeCache(key, value);
        if (result == null) {
            if (!value.isEmpty()) file.delete();
            return null;
        }
        HOME_LOADED.putIfAbsent(key, Math.max(0L, file.lastModified()));
        return result;
    }

    private static Result readBundledHome(@NonNull Site site) {
        String asset = bundledHomeAsset(site);
        if (asset == null) return null;
        try (java.io.InputStream stream = App.get().getAssets().open(asset)) {
            Result result = parseHomeCache(homeCacheKey(site), Path.read(stream));
            if (result != null) {
                setTypes(site, result);
                HOME_LOADED.put(homeCacheKey(site), 0L);
                return result;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String bundledHomeAsset(@NonNull Site site) {
        String api = site.getApi();
        if (api.contains("360zy.com")) return "z10/home-360.json";
        if (api.contains("aigua1.php")) return "z10/home-aigua.json";
        return null;
    }

    private static Result parseHomeCache(String key, String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            Result result = Result.fromJson(value);
            if (result.getTypes().isEmpty() && result.getList().isEmpty()) return null;
            HOME_CACHE.put(key, value);
            return result;
        } catch (Throwable e) {
            HOME_CACHE.remove(key);
            return null;
        }
    }

    private static void refreshHomeInBackground(@NonNull Site site, String key) {
        long loaded = HOME_LOADED.getOrDefault(key, 0L);
        if (loaded > 0 && System.currentTimeMillis() - loaded < HOME_CACHE_TTL) return;
        if (!HOME_REFRESHING.add(key)) return;
        Task.submit(() -> {
            try {
                long timeoutMs = site.getType() <= 2 && PortalSources.isHome(VodConfig.getUrl()) ? HOME_REFRESH_TIMEOUT_MS : 0L;
                Result result = fetchHomeContent(site, timeoutMs);
                if (result.getTypes().isEmpty() && result.getList().isEmpty()) {
                    failoverHome(site);
                    return;
                }
                saveHomeCache(key, result);
                App.post(RefreshEvent::home);
            } catch (Throwable e) {
                Log.w(TAG, "Background home refresh failed for " + site.getKey(), e);
                failoverHome(site);
            } finally {
                HOME_REFRESHING.remove(key);
            }
        });
    }

    private static boolean canAutoFailover(@NonNull Site site) {
        return PortalSources.isHome(VodConfig.getUrl())
                && site.equals(VodConfig.get().getHome())
                && !site.getKey().isEmpty()
                && HOME_FAILOVER_TRIED.add(site.getKey());
    }

    private static Result failoverHome(@NonNull Site failed) {
        if (!canAutoFailover(failed)) return null;
        for (Site candidate : VodConfig.get().getSites()) {
            if (candidate == null || candidate.equals(failed) || candidate.getType() != 1 || !SensitiveContent.isSiteVisible(candidate)) continue;
            try {
                Result result = fetchHomeContent(candidate, HOME_FAILOVER_TIMEOUT_MS);
                if (result.getTypes().isEmpty() && result.getList().isEmpty()) continue;
                saveHomeCache(homeCacheKey(candidate), result);
                Log.w(TAG, "Auto-failover home site from " + failed.getKey() + " to " + candidate.getKey());
                App.post(() -> {
                    if (failed.equals(VodConfig.get().getHome())) VodConfig.get().setHome(candidate);
                });
                return result;
            } catch (Throwable e) {
                Log.w(TAG, "Failover candidate failed: " + candidate.getKey(), e);
            }
        }
        return null;
    }

    private static void saveHomeCache(String key, @NonNull Result result) {
        if (result.getTypes().isEmpty() && result.getList().isEmpty()) return;
        String value = App.gson().toJson(result);
        HOME_CACHE.put(key, value);
        HOME_LOADED.put(key, System.currentTimeMillis());
        Path.write(Path.cache("z10-home-" + Util.md5(key) + ".json"), value.getBytes(StandardCharsets.UTF_8));
    }

    @NonNull
    public static Result categoryContent(@NonNull String key, @NonNull String tid, @NonNull String page, boolean filter, @NonNull HashMap<String, String> extend) throws Exception {
        SpiderDebug.log("category", "key=%s,tid=%s,page=%s,filter=%s,extend=%s", key, tid, page, filter, extend);
        Site site = VodConfig.get().getSite(key);
        if (isSpider(site)) {
            String categoryContent = site.recent().spider().categoryContent(tid, page, filter, extend);
            SpiderDebug.log("category", categoryContent);
            return Result.fromJson(categoryContent);
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            if (site.getType() == 1 && !extend.isEmpty()) params.put("f", App.gson().toJson(extend));
            if (site.getType() == 4) params.put("ext", Util.base64(App.gson().toJson(extend), Util.URL_SAFE));
            params.put("ac", ac(site.getType()));
            params.put("t", tid);
            params.put("pg", page);
            String categoryContent = call(site, params);
            SpiderDebug.log("category", categoryContent);
            return Result.fromType(site.getType(), categoryContent);
        }
    }

    @NonNull
    public static Result detailContent(@NonNull String key, @NonNull String id) throws Exception {
        SpiderDebug.log("detail", "key=%s,id=%s", key, id);
        Site site = VodConfig.get().getSite(key);
        if (site.isEmpty() && PUSH.equals(key)) {
            Vod vod = new Vod();
            vod.setId(id);
            vod.setName(id);
            vod.setPlayUrl(id);
            vod.setPlayFrom(ResUtil.getString(R.string.push));
            vod.setPic(ResUtil.getString(R.string.push_image));
            Source.get().parse(vod.setFlags());
            return Result.vod(vod);
        } else if (isSpider(site)) {
            String detailContent = site.recent().spider().detailContent(Arrays.asList(id));
            SpiderDebug.log("detail", detailContent);
            Result result = Result.fromJson(detailContent);
            Source.get().parse(result.getVod().setFlags());
            return result;
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("ac", ac(site.getType()));
            params.put("ids", id);
            String detailContent = call(site, params);
            SpiderDebug.log("detail", detailContent);
            Result result = Result.fromType(site.getType(), detailContent);
            Source.get().parse(result.getVod().setFlags());
            return result;
        }
    }

    @NonNull
    public static Result playerContent(@NonNull String key, @NonNull String flag, @NonNull String id) throws Exception {
        SpiderDebug.log("player", "key=%s,flag=%s,id=%s", key, flag, id);
        Site site = VodConfig.get().getSite(key);
        Source.get().stop();
        if (site.getType() == 3) {
            String playerContent = site.recent().spider().playerContent(flag, id, VodConfig.get().getFlags());
            SpiderDebug.log("player", playerContent);
            Result result = Result.fromJson(playerContent);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.setUrl(Source.get().fetch(result));
            result.setHeader(site.getHeader());
            result.setKey(key);
            return result;
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("play", id);
            params.put("flag", flag);
            String playerContent = call(site, params);
            SpiderDebug.log("player", playerContent);
            Result result = Result.fromJson(playerContent);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.setUrl(Source.get().fetch(result));
            result.setHeader(site.getHeader());
            return result;
        } else if (site.isEmpty() && "push_agent".equals(key)) {
            Result result = new Result();
            result.setUrl(id);
            result.setParse(0);
            result.setFlag(flag);
            result.setUrl(Source.get().fetch(result));
            SpiderDebug.log("player", result.toString());
            return result;
        } else {
            Result result = new Result();
            result.setUrl(id);
            result.setFlag(flag);
            result.setHeader(site.getHeader());
            result.setPlayUrl(site.getPlayUrl());
            result.setParse(Sniffer.isVideoFormat(id) && result.getPlayUrl().isEmpty() ? 0 : 1);
            result.setUrl(Source.get().fetch(result));
            SpiderDebug.log("player", result.toString());
            return result;
        }
    }

    @NonNull
    public static Result searchContent(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {
        SpiderDebug.log("search", "site=%s,keyword=%s,quick=%s,page=%s", site.getName(), keyword, quick, page);
        boolean hasPage = !page.equals("1");
        if (isSpider(site)) {
            String searchContent = hasPage ? site.spider().searchContent(keyword, quick, page) : site.spider().searchContent(keyword, quick);
            SpiderDebug.log("search", searchContent);
            Result result = Result.fromJson(searchContent);
            for (Vod vod : result.getList()) vod.setSite(site);
            return result;
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("wd", keyword);
            params.put("quick", String.valueOf(quick));
            params.put("extend", "");
            if (hasPage) params.put("pg", page);
            String searchContent = call(site, params);
            SpiderDebug.log("search", searchContent);
            Result result = fetchPic(site, Result.fromType(site.getType(), searchContent));
            for (Vod vod : result.getList()) vod.setSite(site);
            return result;
        }
    }

    @NonNull
    public static Result action(@NonNull String key, @NonNull String action) throws Exception {
        Site site = VodConfig.get().getSite(key);
        SpiderDebug.log("action", "key=%s,action=%s", key, action);
        if (site.getType() == 3) return Result.fromJson(site.recent().spider().action(action));
        if (site.getType() == 4) return Result.fromJson(OkHttp.string(action));
        return Result.empty();
    }

    @NonNull
    public static Result fetchPic(@NonNull Site site, @NonNull Result result) throws Exception {
        return fetchPic(site, result, 0L);
    }

    @NonNull
    public static Result fetchPic(@NonNull Site site, @NonNull Result result, long timeoutMs) throws Exception {
        if (site.getType() > 2 || result.getList().isEmpty() || !result.getVod().getPic().isEmpty()) return result;
        ArrayList<String> ids = new ArrayList<>();
        boolean empty = site.getCategories().isEmpty();
        for (Vod item : result.getList()) if (empty || site.getCategories().contains(item.getTypeName())) ids.add(item.getId());
        if (ids.size() < 6) {
            ids.clear();
            for (Vod item : result.getList()) ids.add(item.getId());
        }
        if (ids.isEmpty()) return result.clear();
        ArrayMap<String, String> params = new ArrayMap<>();
        params.put("ac", ac(site.getType()));
        params.put("ids", TextUtils.join(",", ids));
        Call call = timeoutMs > 0
                ? OkHttp.client(timeoutMs).newCall(new Request.Builder().url(OkHttp.buildUrl(site.getApi(), params)).headers(Headers.of(site.getHeader())).build())
                : OkHttp.newCall(site.getApi(), site.getHeader(), params);
        try (Response response = call.execute()) {
            result.setList(Result.fromType(site.getType(), response.body().string()).getList());
            return result;
        }
    }

    private static void setTypes(@NonNull Site site, @NonNull Result result) {
        result.getTypes().stream().filter(type -> result.getFilters().containsKey(type.getTypeId())).forEach(type -> type.setFilters(result.getFilters().get(type.getTypeId())));
        if (site.getCategories().isEmpty()) return;
        Map<String, Class> typeByName = new HashMap<>();
        result.getTypes().forEach(type -> typeByName.put(type.getTypeName(), type));
        List<Class> types = site.getCategories().stream().map(typeByName::get).filter(Objects::nonNull).toList();
        if (!types.isEmpty()) result.setTypes(types);
    }
}
