package com.fongmi.android.tv;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.os.HandlerCompat;

import com.fongmi.android.tv.utils.Notify;
import com.fongmi.hook.Hook;
import com.github.catvod.Init;
import com.google.gson.Gson;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

public class App extends Application implements Application.ActivityLifecycleCallbacks {

    public interface BackgroundListener {
        void onBackgroundChanged(boolean inBackground);
    }

    private static volatile App instance;

    private final Set<Activity> startedActivities = Collections.newSetFromMap(new IdentityHashMap<>());
    private final CopyOnWriteArrayList<BackgroundListener> backgroundListeners = new CopyOnWriteArrayList<>();
    private final Handler handler;
    private final Gson gson;
    private final long time;

    private volatile boolean inBackground = true;
    private Activity activity;
    private Hook hook;

    public App() {
        instance = this;
        gson = new Gson();
        time = System.currentTimeMillis();
        handler = HandlerCompat.createAsync(Looper.getMainLooper());
    }

    public static App get() {
        return instance;
    }

    public static Gson gson() {
        return get().gson;
    }

    public static long time() {
        return get().time;
    }

    public static Activity activity() {
        return get().activity;
    }

    public static boolean isInBackground() {
        App app = get();
        return app == null || app.inBackground;
    }

    public static void addBackgroundListener(BackgroundListener listener) {
        App app = get();
        if (app != null && listener != null) app.backgroundListeners.addIfAbsent(listener);
    }

    public static void removeBackgroundListener(BackgroundListener listener) {
        App app = get();
        if (app != null && listener != null) app.backgroundListeners.remove(listener);
    }

    public static void post(Runnable runnable) {
        get().handler.post(runnable);
    }

    public static void post(Runnable runnable, long delayMillis) {
        get().handler.removeCallbacks(runnable);
        if (delayMillis >= 0) get().handler.postDelayed(runnable, delayMillis);
    }

    public static void removeCallbacks(Runnable runnable) {
        get().handler.removeCallbacks(runnable);
    }

    public static void removeCallbacks(Runnable... runnable) {
        for (Runnable r : runnable) get().handler.removeCallbacks(r);
    }

    public void setHook(Hook hook) {
        this.hook = hook;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        Init.set(base);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notify.createChannel();
        registerActivityLifecycleCallbacks(this);
    }

    @Override
    public PackageManager getPackageManager() {
        return hook != null ? hook : getBaseContext().getPackageManager();
    }

    @Override
    public String getPackageName() {
        return hook != null ? hook.getPackageName() : getBaseContext().getPackageName();
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
        if (activity != activity()) this.activity = activity;
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
        if (activity == activity()) this.activity = null;
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
    }

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
        startedActivities.remove(activity);
        if (startedActivities.isEmpty() && !activity.isChangingConfigurations()) {
            updateBackgroundState(true);
        }
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
    }

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
        startedActivities.add(activity);
        updateBackgroundState(false);
    }

    @Override
    public void onActivityStopped(@NonNull Activity activity) {
        startedActivities.remove(activity);
        if (startedActivities.isEmpty() && !activity.isChangingConfigurations()) {
            updateBackgroundState(true);
        }
    }

    private void updateBackgroundState(boolean background) {
        if (this.inBackground == background) return;
        this.inBackground = background;
        for (BackgroundListener listener : backgroundListeners) {
            listener.onBackgroundChanged(background);
        }
    }
}