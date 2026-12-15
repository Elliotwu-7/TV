package com.fongmi.android.tv.setting;

import com.github.catvod.utils.Prefers;

public class PreloadSetting {

    public static final int MIN_THREADS = 1;
    public static final int DEFAULT_THREADS = 2;
    public static final int MAX_THREADS = 3;
    public static final int MIN_SIZE_MB = 128;
    public static final int MAX_SIZE_MB = 512;
    public static final int STEP_SIZE_MB = 128;
    public static final int MIN_TIME_SECONDS = 10;
    public static final int DEFAULT_TIME_SECONDS = 20;
    public static final int MAX_TIME_SECONDS = 30;
    public static final int STEP_TIME_SECONDS = 10;

    public static boolean isPreload() {
        return Prefers.getBoolean("preload");
    }

    public static void putPreload(boolean preload) {
        Prefers.put("preload", preload);
    }

    public static int clampThreads(int threads) {
        return Math.clamp(threads, MIN_THREADS, MAX_THREADS);
    }

    public static int getPreloadThreads() {
        return clampThreads(Prefers.getInt("preload_threads", DEFAULT_THREADS));
    }

    public static void putPreloadThreads(int threads) {
        Prefers.put("preload_threads", clampThreads(threads));
    }

    public static int clampSizeMb(int rawSize) {
        int size = Math.clamp(rawSize, MIN_SIZE_MB, MAX_SIZE_MB);
        return Math.clamp(MIN_SIZE_MB + (long) Math.round((float) (size - MIN_SIZE_MB) / STEP_SIZE_MB) * STEP_SIZE_MB, MIN_SIZE_MB, MAX_SIZE_MB);
    }

    public static int getPreloadSizeMb() {
        return clampSizeMb(Prefers.getInt("preload_size", MIN_SIZE_MB));
    }

    public static void putPreloadSizeMb(int size) {
        Prefers.put("preload_size", clampSizeMb(size));
    }

    public static long getPreloadSizeBytes() {
        return getPreloadSizeMb() * 1024L * 1024L;
    }

    public static int clampTimeSeconds(int rawSeconds) {
        int seconds = Math.clamp(rawSeconds, MIN_TIME_SECONDS, MAX_TIME_SECONDS);
        return Math.clamp(MIN_TIME_SECONDS + (long) Math.round((float) (seconds - MIN_TIME_SECONDS) / STEP_TIME_SECONDS) * STEP_TIME_SECONDS, MIN_TIME_SECONDS, MAX_TIME_SECONDS);
    }

    public static int getPreloadTimeSeconds() {
        return clampTimeSeconds(Prefers.getInt("preload_time", DEFAULT_TIME_SECONDS));
    }

    public static void putPreloadTimeSeconds(int seconds) {
        Prefers.put("preload_time", clampTimeSeconds(seconds));
    }

    public static long getPreloadDurationMs() {
        return getPreloadTimeSeconds() * 1000L;
    }
}
