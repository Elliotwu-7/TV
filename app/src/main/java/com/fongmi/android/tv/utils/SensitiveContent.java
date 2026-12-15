package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Epg;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Filter;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Value;
import com.fongmi.android.tv.bean.Vod;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Session-only guard for sources that contain adult content. */
public final class SensitiveContent {

    private static final String PASSWORD = "miao";
    private static final List<String> SITE_KEYS = List.of("采集集合", "js集合", "php集合", "python集合");
    private static final List<String> SITE_KEYWORDS = List.of(
            "nsfw", "r18", "r-18", "18禁", "18+", "porn", "porno", "adult", "hentai",
            "xxx", "av资源", "av视频", "av片", "av女优", "av电影",
            "瑟瑟", "涩涩", "色色", "色情", "情色", "淫秽", "里番", "禁漫",
            "h漫", "h动画", "h动漫", "h小说", "麻豆", "蜜桃传媒", "天美传媒",
            "星空传媒", "果冻传媒", "91制片", "探花", "onlyfans", "fansly");
    private static final List<String> SITE_APIS = List.of(
            "/cj/cjjh.php", "cjjh.php", "/js.php", "/php.php", "/py.php");
    private static final List<String> CONTENT_KEYWORDS = List.of(
            "nsfw", "r18", "r-18", "18禁", "18+", "porn", "porno", "adult", "hentai",
            "sexvideo", "sextape", "xxx", "onlyfans", "fansly",
            "瑟瑟", "涩涩", "色色", "色情", "情色", "淫秽",
            "成人视频", "成人片", "成人影片", "成人动画", "成人动漫", "成人漫画",
            "成人小说", "成人影院", "成人直播", "成人福利", "成人激情", "成人av",
            "福利资源", "福利姬", "福利视频", "福利片", "里番", "禁漫", "h漫",
            "h动画", "h动漫", "h小说", "黄片", "黄播", "黄网", "a片", "av片",
            "av视频", "av电影", "av女优", "av资源", "番号", "无码", "有码",
            "麻豆", "蜜桃传媒", "天美传媒", "星空传媒", "果冻传媒", "91制片",
            "探花", "约炮", "裸聊", "裸舞", "自慰", "做爱", "性爱", "啪啪",
            "一夜情", "激情视频", "午夜视频", "两性视频", "伦理视频", "伦理片",
            "三级伦理", "三级片", "擦边短剧", "擦边视频", "制服诱惑", "ai换脸",
            "偷拍视频", "人妻视频", "少妇视频", "萝莉资源", "萝莉视频", "未成年");

    private static volatile boolean unlocked;

    private SensitiveContent() {
    }

    public static boolean isUnlocked() {
        return unlocked;
    }

    public static boolean unlock(String password) {
        if (!isPassword(password)) return false;
        unlocked = true;
        return true;
    }

    public static boolean isPassword(String password) {
        return PASSWORD.equals(password == null ? "" : password.trim());
    }

    public static boolean isSensitiveSite(Site site) {
        return site != null && isSensitiveSite(site.getKey(), site.getName(), site.getApi());
    }

    public static boolean isSiteVisible(Site site) {
        return unlocked || !isSensitiveSite(site);
    }

    public static boolean isSensitiveSite(String key, String name, String api) {
        return contains(key, SITE_KEYS) || contains(name, SITE_KEYS)
                || isSensitiveText(key) || isSensitiveText(name) || contains(api, SITE_APIS);
    }

    public static boolean isSensitiveText(String value) {
        return contains(value, SITE_KEYWORDS) || contains(value, CONTENT_KEYWORDS);
    }

    public static boolean isSensitiveType(Class type) {
        return type != null && isSensitiveText(type.getTypeName());
    }

    public static boolean isTypeVisible(Class type) {
        return unlocked || !isSensitiveType(type);
    }

    public static List<Class> filterTypes(List<Class> items) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || items == null || items.isEmpty()) return items;
        List<Class> filtered = new ArrayList<>();
        boolean changed = false;
        for (Class item : items) {
            if (item == null || isSensitiveType(item)) {
                changed = true;
                continue;
            }
            List<Filter> filters = filterFilters(item.getFilters());
            if (sameItems(filters, item.getFilters())) filtered.add(item);
            else {
                changed = true;
                filtered.add(copyClass(item, filters));
            }
        }
        return changed ? filtered : items;
    }

    public static boolean isSensitiveFilter(Filter filter) {
        return filter != null && (isSensitiveText(filter.getName()) || isSensitiveText(filter.getKey()));
    }

    public static List<Filter> filterFilters(List<Filter> items) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || items == null || items.isEmpty()) return items;
        List<Filter> filtered = new ArrayList<>();
        boolean changed = false;
        for (Filter item : items) {
            if (item == null || isSensitiveFilter(item)) {
                changed = true;
                continue;
            }
            boolean valueChanged = false;
            for (Value value : item.getValue()) {
                if (isSensitiveValue(value)) {
                    valueChanged = true;
                    break;
                }
            }
            if (!valueChanged) {
                filtered.add(item);
                continue;
            }
            changed = true;
            Filter copy = item.copy();
            copy.getValue().removeIf(SensitiveContent::isSensitiveValue);
            if (!copy.getValue().isEmpty()) filtered.add(copy);
        }
        return changed ? filtered : items;
    }

    public static boolean isSensitiveValue(Value value) {
        return value != null && (isSensitiveText(value.getN()) || isSensitiveText(value.getV()));
    }

    public static boolean isSensitiveVod(Vod vod) {
        if (vod == null) return false;
        if (vod.getSite() != null && isSensitiveSite(vod.getSite())) return true;
        return isSensitiveText(vod.getName())
                || isSensitiveText(vod.getTypeName())
                || isSensitiveText(vod.getRemarks())
                || isSensitiveText(vod.getContent())
                || isSensitiveText(vod.getPlayFrom())
                || isSensitiveText(vod.getYear())
                || isSensitiveText(vod.getArea())
                || isSensitiveText(vod.getDirector())
                || isSensitiveText(vod.getActor())
                || isSensitiveText(vod.getTag())
                || isSensitiveText(vod.getAction());
    }

    public static boolean isVodVisible(Vod vod) {
        return unlocked || !isSensitiveVod(vod);
    }

    public static Vod filterVod(Vod item) {
        if (item == null) return null;
        if (unlocked) return item;
        if (isSensitiveVod(item)) return null;
        List<Flag> flags = filterFlags(item.getFlags());
        if (flags.isEmpty() && !item.getFlags().isEmpty()) return null;
        return sameItems(flags, item.getFlags()) ? item : copyVod(item, flags);
    }

    public static List<Vod> filterVods(List<Vod> items) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || items == null || items.isEmpty()) return items;
        List<Vod> filtered = new ArrayList<>();
        boolean changed = false;
        for (Vod item : items) {
            if (item == null || isSensitiveVod(item)) {
                changed = true;
                continue;
            }
            List<Flag> flags = filterFlags(item.getFlags());
            if (flags.isEmpty() && !item.getFlags().isEmpty()) {
                changed = true;
                continue;
            }
            if (sameItems(flags, item.getFlags())) filtered.add(item);
            else {
                changed = true;
                filtered.add(copyVod(item, flags));
            }
        }
        return changed ? filtered : items;
    }

    public static boolean isSensitiveFlag(Flag flag) {
        return flag != null && (isSensitiveText(flag.getFlag()) || isSensitiveText(flag.getShow()));
    }

    public static List<Flag> filterFlags(List<Flag> items) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || items == null || items.isEmpty()) return items;
        List<Flag> filtered = new ArrayList<>();
        boolean changed = false;
        for (Flag item : items) {
            if (item == null || isSensitiveFlag(item)) {
                changed = true;
                continue;
            }
            List<Episode> episodes = item.getEpisodes();
            if (episodes == null || episodes.isEmpty()) {
                filtered.add(item);
                continue;
            }
            List<Episode> visible = filterEpisodes(episodes);
            if (visible.isEmpty()) {
                changed = true;
                continue;
            }
            if (sameItems(visible, episodes)) filtered.add(item);
            else {
                changed = true;
                filtered.add(copyFlag(item, visible));
            }
        }
        return changed ? filtered : items;
    }

    public static boolean isSensitiveEpisode(Episode episode) {
        return episode != null && (isSensitiveText(episode.getName()) || isSensitiveText(episode.getDesc()));
    }

    public static List<Episode> filterEpisodes(List<Episode> items) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || items == null || items.isEmpty()) return items;
        List<Episode> filtered = new ArrayList<>();
        boolean changed = false;
        for (Episode item : items) {
            if (item == null || isSensitiveEpisode(item)) {
                changed = true;
                continue;
            }
            filtered.add(item);
        }
        return changed ? filtered : items;
    }

    public static boolean isRecordVisible(String siteKey, String siteName) {
        return isRecordVisible(siteKey, siteName, "");
    }

    public static boolean isRecordVisible(String siteKey, String siteName, String vodName) {
        return unlocked || (!isSensitiveSite(siteKey, siteName, "") && !isSensitiveText(vodName));
    }

    public static boolean isLaunchVisible(String siteKey, String vodName) {
        return isRecordVisible(siteKey, "", vodName);
    }

    public static Result filterResult(Result result) {
        if (result == null) return Result.empty();
        if (unlocked) return result;
        List<Class> types = filterTypes(result.getTypes());
        List<Vod> list = filterVods(result.getList());
        LinkedHashMap<String, List<Filter>> filters = filterFilterMap(result.getFilters());
        if (sameItems(types, result.getTypes()) && sameItems(list, result.getList()) && sameFilterMap(filters, result.getFilters())) return result;
        Result copy = copyResult(result);
        copy.setTypes(types == null ? new ArrayList<>() : new ArrayList<>(types));
        copy.setList(list == null ? new ArrayList<>() : new ArrayList<>(list));
        copy.setFilters(filters);
        return copy;
    }

    public static boolean isSensitiveLive(Live live) {
        return live != null && (isSensitiveText(live.getName()) || isSensitiveText(live.getUrl())
                || isSensitiveText(live.getApi()) || isSensitiveText(live.getJar()));
    }

    public static boolean isLiveVisible(Live live) {
        return unlocked || !isSensitiveLive(live);
    }

    public static List<Live> filterLives(List<Live> items) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || items == null || items.isEmpty()) return items;
        List<Live> filtered = new ArrayList<>();
        boolean changed = false;
        for (Live item : items) {
            if (item == null || isSensitiveLive(item)) changed = true;
            else filtered.add(item);
        }
        return changed ? filtered : items;
    }

    public static boolean isSensitiveGroup(Group group) {
        return group != null && isSensitiveText(group.getName());
    }

    public static boolean isGroupVisible(Group group) {
        return unlocked || !isSensitiveGroup(group);
    }

    public static boolean isSensitiveChannel(Channel channel) {
        return channel != null && (isSensitiveText(channel.getName()) || isSensitiveText(channel.getShow())
                || isSensitiveText(channel.getTvgName()) || isSensitiveText(channel.getTvgId())
                || isSensitiveText(channel.getEpg()));
    }

    public static boolean isChannelVisible(Channel channel) {
        return unlocked || !isSensitiveChannel(channel);
    }

    public static List<Group> filterGroups(List<Group> items) {
        return filterGroups(items, true);
    }

    public static List<Group> filterGroups(List<Group> items, boolean includeHidden) {
        if (items == null || items.isEmpty()) return items;
        boolean isUnlocked = unlocked;
        if (isUnlocked && includeHidden) return items;
        List<Group> filtered = new ArrayList<>();
        boolean changed = false;
        for (Group item : items) {
            if (item == null || (!includeHidden && item.isHidden()) || (!isUnlocked && isSensitiveGroup(item))) {
                changed = true;
                continue;
            }
            List<Channel> channels = isUnlocked ? item.getChannel() : filterChannels(item);
            if (channels.isEmpty() && !item.getChannel().isEmpty() && !item.isKeep()) {
                changed = true;
                continue;
            }
            if (sameItems(channels, item.getChannel())) {
                filtered.add(item);
                continue;
            }
            changed = true;
            Group copy = new Group(item.getName(), true);
            copy.setPass(item.getPass());
            copy.setSelected(item.isSelected());
            copy.setPosition(item.getPosition());
            copy.setWidth(item.getWidth());
            copy.setChannel(new ArrayList<>(channels));
            for (Channel channel : copy.getChannel()) channel.setGroup(copy);
            filtered.add(copy);
        }
        return changed ? filtered : items;
    }

    public static List<Channel> filterChannels(Group group) {
        if (group == null) return List.of();
        List<Channel> channels = group.getChannel();
        if (unlocked || channels.isEmpty()) return channels;
        boolean hasSensitive = false;
        for (Channel item : channels) {
            if (item == null || isSensitiveChannel(item)) {
                hasSensitive = true;
                break;
            }
        }
        if (!hasSensitive) return channels;
        List<Channel> filtered = new ArrayList<>();
        for (Channel item : channels) {
            if (item != null && !isSensitiveChannel(item)) filtered.add(copyChannel(item, group));
        }
        return filtered;
    }

    public static boolean isSensitiveEpgData(EpgData data) {
        return data != null && isSensitiveText(data.getTitle());
    }

    public static Epg filterEpg(Epg epg) {
        boolean isUnlocked = unlocked;
        if (isUnlocked || epg == null || epg.getList().isEmpty()) return epg;
        List<EpgData> filtered = new ArrayList<>();
        boolean changed = false;
        for (EpgData item : epg.getList()) {
            if (item == null || isSensitiveEpgData(item)) changed = true;
            else filtered.add(changed ? copyEpgData(item) : item);
        }
        if (!changed) return epg;
        List<EpgData> copies = new ArrayList<>();
        for (EpgData item : filtered) copies.add(copyEpgData(item));
        Epg copy = Epg.create(epg.getKey(), epg.getDate());
        copy.setWidth(epg.getWidth());
        copy.setList(copies);
        return copy;
    }

    public static boolean isSensitiveKeep(com.fongmi.android.tv.bean.Keep keep) {
        return keep != null && (isSensitiveText(keep.getKey()) || isSensitiveText(keep.getSiteName()) || isSensitiveText(keep.getVodName()));
    }

    public static boolean isKeepVisible(com.fongmi.android.tv.bean.Keep keep) {
        return unlocked || !isSensitiveKeep(keep);
    }

    private static LinkedHashMap<String, List<Filter>> filterFilterMap(LinkedHashMap<String, List<Filter>> items) {
        if (items == null || items.isEmpty()) return items;
        LinkedHashMap<String, List<Filter>> filtered = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<String, List<Filter>> entry : items.entrySet()) {
            if (isSensitiveText(entry.getKey())) {
                changed = true;
                continue;
            }
            List<Filter> values = filterFilters(entry.getValue());
            filtered.put(entry.getKey(), values);
            if (!sameItems(values, entry.getValue())) changed = true;
        }
        return changed ? filtered : items;
    }

    private static Class copyClass(Class item, List<Filter> filters) {
        Class copy = App.gson().fromJson(App.gson().toJson(item), Class.class);
        copy.setFilters(filters);
        copy.setSelected(item.isSelected());
        return copy;
    }

    private static Vod copyVod(Vod item, List<Flag> flags) {
        Vod copy = App.gson().fromJson(App.gson().toJson(item), Vod.class);
        copy.setFlags(flags);
        copy.setSite(item.getSite());
        return copy;
    }

    private static Flag copyFlag(Flag item, List<Episode> episodes) {
        Flag copy = App.gson().fromJson(App.gson().toJson(item), Flag.class);
        copy.setEpisodes(episodes);
        copy.setPosition(item.getPosition());
        if (item.isSelected()) copy.setSelected(copy);
        return copy;
    }

    private static Result copyResult(Result item) {
        Result copy = App.gson().fromJson(App.gson().toJson(item), Result.class);
        return copy == null ? Result.empty() : copy;
    }

    private static Channel copyChannel(Channel item, Group group) {
        Channel copy = Channel.create(item);
        copy.setUrls(new ArrayList<>(item.getUrls()));
        copy.setHeader(new HashMap<>(item.getHeader()));
        List<Epg> epgs = new ArrayList<>();
        for (Epg epg : item.getDataList()) epgs.add(copyEpg(epg));
        copy.setDataList(epgs);
        copy.setSelected(item.isSelected());
        copy.setIndex(item.getIndex());
        copy.setGroup(group);
        return copy;
    }

    private static Epg copyEpg(Epg item) {
        Epg copy = Epg.create(item.getKey(), item.getDate());
        copy.setWidth(item.getWidth());
        List<EpgData> list = new ArrayList<>();
        for (EpgData data : item.getList()) list.add(copyEpgData(data));
        copy.setList(list);
        return copy;
    }

    private static EpgData copyEpgData(EpgData item) {
        EpgData copy = new EpgData();
        copy.setTitle(item.getTitle());
        copy.setStart(item.getStart());
        copy.setEnd(item.getEnd());
        copy.setSelected(item.isSelected());
        copy.setStartTime(item.getStartTime());
        copy.setEndTime(item.getEndTime());
        return copy;
    }

    private static boolean sameFilterMap(LinkedHashMap<String, List<Filter>> first, LinkedHashMap<String, List<Filter>> second) {
        if (first == second) return true;
        if (first == null || second == null || first.size() != second.size()) return false;
        for (Map.Entry<String, List<Filter>> entry : first.entrySet()) {
            if (!second.containsKey(entry.getKey()) || !sameItems(entry.getValue(), second.get(entry.getKey()))) return false;
        }
        return true;
    }

    private static <T> boolean sameItems(List<T> first, List<T> second) {
        if (first == second) return true;
        if (first == null || second == null || first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++) if (first.get(i) != second.get(i)) return false;
        return true;
    }

    private static boolean contains(String value, List<String> needles) {
        if (value == null || value.isEmpty()) return false;
        String text = normalize(value);
        String compact = compact(text);
        for (String needle : needles) {
            String key = normalize(needle);
            if (key.isEmpty()) continue;
            if (isAscii(key) ? containsAsciiWord(text, key) : text.contains(key) || compact.contains(compact(key))) return true;
        }
        return false;
    }

    private static boolean containsAsciiWord(String text, String key) {
        int from = 0;
        while (true) {
            int index = text.indexOf(key, from);
            if (index < 0) return false;
            int end = index + key.length();
            boolean left = index == 0 || !isAsciiWord(text.charAt(index - 1));
            boolean right = end >= text.length() || !isAsciiWord(text.charAt(end));
            if (left && right) return true;
            from = index + 1;
        }
    }

    private static boolean isAsciiWord(char value) {
        return value >= 'a' && value <= 'z' || value >= '0' && value <= '9';
    }

    private static boolean isAscii(String value) {
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) > 127) return false;
        return true;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).trim();
    }

    private static String compact(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '+') builder.append(c);
        }
        return builder.toString();
    }
}
