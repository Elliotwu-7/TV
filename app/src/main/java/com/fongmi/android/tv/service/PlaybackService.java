package com.fongmi.android.tv.service;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.session.CommandButton;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.MediaLibraryService;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import androidx.media3.session.MediaSession;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionCommands;
import androidx.media3.session.SessionError;
import androidx.media3.session.SessionResult;
import androidx.media3.ui.danmaku.DanmakuConfig;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.browse.BrowseTree;
import com.fongmi.android.tv.event.ActionEvent;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.media.PlaySpec;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.UserUtil;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public class PlaybackService extends MediaLibraryService implements MediaLibrarySession.Callback, PlayerManager.Callback {

    public static final String LOCAL_BIND_ACTION = BuildConfig.APPLICATION_ID.concat(".LOCAL_BIND");

    private static final String TAG = "PlaybackService";
    private static final SessionCommand COMMAND_REPEAT = new SessionCommand(ActionEvent.REPEAT, Bundle.EMPTY);
    private static final String ACTION_MEDIA_BROWSER_SERVICE = "android.media.browse.MediaBrowserService";

    private static volatile boolean running;

    private final List<PlayerCallback> playerCallbacks = new CopyOnWriteArrayList<>();
    private final Runnable backgroundReleaseTask = this::onBackgroundReleaseTimeout;
    private final App.BackgroundListener backgroundListener = this::onBackgroundChanged;
    private final MediaClients clients = new MediaClients();
    private final IBinder binder = new LocalBinder();

    private NavigationCallback navigationCallback;
    private boolean backgroundReleaseScheduled;
    private MediaLibrarySession session;
    private boolean headlessSystemUser;
    private Runnable onNewBinding;
    private PlayerManager player;
    private String navigationKey;
    private Player sessionPlayer;

    public static boolean isRunning() {
        return running;
    }

    public void replaceBinding(Runnable callback) {
        if (onNewBinding != null) onNewBinding.run();
        onNewBinding = callback;
    }

    public PlayerManager player() {
        return player;
    }

    private boolean hasNavigationCallback() {
        return navigationCallback != null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        headlessSystemUser = UserUtil.isHeadlessSystemUser(this);
        if (headlessSystemUser) {
            Log.i(TAG, "Skip initialization on headless system user 0");
            return;
        }
        running = true;
        player = new PlayerManager(this);
        sessionPlayer = player.getPlayer();
        sessionPlayer.addListener(listener);
        session = new MediaLibrarySession.Builder(this, wrap(sessionPlayer), this).build();
        session.setSessionActivity(buildDefaultIntent());
        EventBus.getDefault().register(this);
        App.addBackgroundListener(backgroundListener);
        Server.get().setService(this);
        setupNotification();
        scheduleOrCancelBackgroundRelease();
    }

    private PendingIntent buildDefaultIntent() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (intent == null) intent = new Intent();
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void setupNotification() {
        DefaultMediaNotificationProvider provider = new DefaultMediaNotificationProvider.Builder(this).build();
        session.setMediaButtonPreferences(ImmutableList.of(buildRepeatButton(), buildStopButton()));
        provider.setSmallIcon(R.drawable.ic_notification);
        setMediaNotificationProvider(provider);
    }

    private CommandButton buildStopButton() {
        return new CommandButton.Builder(CommandButton.ICON_STOP).setPlayerCommand(Player.COMMAND_STOP).setDisplayName(getString(R.string.play_stop)).build();
    }

    private CommandButton buildRepeatButton() {
        return new CommandButton.Builder(player.isRepeatOne() ? CommandButton.ICON_REPEAT_ONE : CommandButton.ICON_REPEAT_OFF).setSessionCommand(COMMAND_REPEAT).setDisplayName(getString(R.string.play_repeat)).build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (headlessSystemUser) {
            stopHeadlessSafely(startId);
            return START_NOT_STICKY;
        }
        if (intent != null) handleAction(intent.getAction());
        super.onStartCommand(intent, flags, startId);
        scheduleOrCancelBackgroundRelease();
        return START_NOT_STICKY;
    }

    private void stopHeadlessSafely(int startId) {
        try {
            Notification notification = new NotificationCompat.Builder(this, Notify.DEFAULT)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(getString(R.string.app_name))
                    .setSilent(true)
                    .build();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(Notify.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(Notify.ID, notification);
            }
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        } finally {
            Log.i(TAG, "Stopped PlaybackService safely on headless system user 0");
            if (startId >= 0) stopSelf(startId);
            else stopSelf();
        }
    }

    private void handleAction(String action) {
        if (player == null) return;
        if (ActionEvent.PLAY.equals(action)) player.play();
        else if (ActionEvent.PAUSE.equals(action)) player.pause();
        else if (ActionEvent.PREV.equals(action)) dispatchPrev();
        else if (ActionEvent.NEXT.equals(action)) dispatchNext();
        else if (ActionEvent.STOP.equals(action)) dispatchStop();
        else if (ActionEvent.AUDIO.equals(action)) dispatchAudio();
        else if (ActionEvent.REPEAT.equals(action)) dispatchRepeat();
        else if (ActionEvent.REPLAY.equals(action)) dispatchReplay();
    }

    private boolean isLocalBind(Intent intent) {
        return LOCAL_BIND_ACTION.equals(intent != null ? intent.getAction() : null);
    }

    private boolean isBrowserBind(Intent intent) {
        return ACTION_MEDIA_BROWSER_SERVICE.equals(intent != null ? intent.getAction() : null);
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (headlessSystemUser) {
            stopSelf();
            return null;
        }
        if (isLocalBind(intent)) return binder;
        if (isBrowserBind(intent)) clients.bind();
        return super.onBind(intent);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (headlessSystemUser) return false;
        if (isBrowserBind(intent)) releaseBrowser();
        if (isLocalBind(intent)) tryShutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (headlessSystemUser) {
            stopSelf();
            return;
        }
        if (!isActivelyPlaying()) {
            saveProgress();
            if (player != null) player.suspendForBackground();
            removeForeground();
        }
        tryShutdown();
    }

    @Override
    public void onDisconnected(@NonNull MediaSession session, @NonNull MediaSession.ControllerInfo controller) {
        if (isAppController(controller)) return;
        releaseController(controller);
    }

    @Override
    public void onDestroy() {
        running = false;
        cancelBackgroundRelease();
        App.removeBackgroundListener(backgroundListener);
        releaseSession();
        if (player != null) player.release();
        removeForeground();
        if (Server.get().getService() == this) Server.get().setService(null);
        if (EventBus.getDefault().isRegistered(this)) EventBus.getDefault().unregister(this);
        super.onDestroy();
    }

    private void stopAndClear() {
        if (player == null) return;
        player.stop();
        player.clearMediaItems();
    }

    public void suspend() {
        stopAndClear();
        removeForeground();
        scheduleOrCancelBackgroundRelease();
    }

    public void shutdown() {
        if (!running) return;
        running = false;
        cancelBackgroundRelease();
        stopAndClear();
        stopSelf();
    }

    private void tryShutdown() {
        if (!hasNavigationCallback() && !hasMediaClient()) shutdown();
        else scheduleOrCancelBackgroundRelease();
    }

    private boolean isActivelyPlaying() {
        if (sessionPlayer == null || player == null || player.isSuspended()) return false;
        return PlaybackPolicy.isActivelyPlaying(sessionPlayer.getPlayWhenReady(), sessionPlayer.getPlaybackState());
    }

    private boolean hasActiveClients() {
        return hasNavigationCallback() || hasMediaClient() || hasPlayerCallback();
    }

    private void onBackgroundChanged(boolean inBackground) {
        scheduleOrCancelBackgroundRelease();
    }

    private void cancelBackgroundRelease() {
        backgroundReleaseScheduled = false;
        App.removeCallbacks(backgroundReleaseTask);
    }

    private void scheduleOrCancelBackgroundRelease() {
        if (!running || headlessSystemUser || player == null) {
            cancelBackgroundRelease();
            return;
        }
        if (PlaybackPolicy.shouldScheduleBackgroundRelease(App.isInBackground(), isActivelyPlaying(), player.isSuspended(), hasActiveClients())) {
            if (!backgroundReleaseScheduled) {
                backgroundReleaseScheduled = true;
                Log.i(TAG, "Scheduled background decoder release in " + PlaybackPolicy.BACKGROUND_RELEASE_TIMEOUT_MS + "ms");
                App.post(backgroundReleaseTask, PlaybackPolicy.BACKGROUND_RELEASE_TIMEOUT_MS);
            }
        } else {
            cancelBackgroundRelease();
        }
    }

    private void onBackgroundReleaseTimeout() {
        backgroundReleaseScheduled = false;
        if (!running || headlessSystemUser || player == null) return;
        if (!App.isInBackground() || isActivelyPlaying()) return;
        Log.i(TAG, "Background idle timeout reached: releasing ExoPlayer/OMX decoder and exiting foreground");
        saveProgress();
        boolean released = player.suspendForBackground();
        removeForeground();
        Log.i(TAG, "Background release done: decoderReleased=" + released + ", hasActiveClients=" + hasActiveClients());
        if (!hasActiveClients()) {
            shutdown();
        } else {
            stopSelf();
        }
    }

    private void releaseBrowser() {
        clients.unbind();
        if (!hasMediaClient()) releaseMediaState();
        else tryShutdown();
    }

    private void releaseController(@NonNull MediaSession.ControllerInfo controller) {
        clients.disconnect(controller);
        if (!hasMediaClient()) releaseMediaState();
        else tryShutdown();
    }

    private void releaseMediaState() {
        saveProgress();
        BrowseTree.clear();
        tryShutdown();
    }

    private void releaseSession() {
        if (session == null) return;
        session.release();
        session = null;
    }

    private void removeForeground() {
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void saveProgress() {
        if (hasNavigationCallback() || session == null || player == null) return;
        if (BrowseTree.saveProgress(player.getPosition(), player.getDuration())) {
            session.notifyChildrenChanged("VOD", 0, null);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onConfigEvent(ConfigEvent event) {
        if (session == null) return;
        if (event.isVod()) {
            BrowseTree.clearVod();
            session.notifyChildrenChanged("VOD", 0, null);
        } else if (event.isLive()) {
            BrowseTree.clearLive();
            session.notifyChildrenChanged("LIVE", 0, null);
        }
    }

    @Nullable
    @Override
    public MediaLibrarySession onGetSession(@NonNull MediaSession.ControllerInfo controllerInfo) {
        return headlessSystemUser ? null : session;
    }

    @NonNull
    @Override
    public MediaSession.ConnectionResult onConnect(@NonNull MediaSession session, @NonNull MediaSession.ControllerInfo controller) {
        clients.connect(controller, getPackageName());
        SessionCommands commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(COMMAND_REPEAT).build();
        return new MediaLibrarySession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(commands).build();
    }

    private boolean isAppController(@NonNull MediaSession.ControllerInfo controller) {
        return clients.isSelf(controller, getPackageName());
    }

    @NonNull
    @Override
    public ListenableFuture<SessionResult> onCustomCommand(@NonNull MediaSession session, @NonNull MediaSession.ControllerInfo controller, @NonNull SessionCommand customCommand, @NonNull Bundle args) {
        if (COMMAND_REPEAT.customAction.equals(customCommand.customAction)) {
            dispatchRepeat();
            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
        }
        return MediaLibrarySession.Callback.super.onCustomCommand(session, controller, customCommand, args);
    }

    public boolean hasMediaClient() {
        return clients.hasAny();
    }

    public void setSessionActivity(PendingIntent pendingIntent) {
        if (session != null) session.setSessionActivity(pendingIntent);
    }

    public void resetSessionActivity() {
        setSessionActivity(buildDefaultIntent());
    }

    public void setNavigationCallback(NavigationCallback navigationCallback, String key) {
        this.navigationCallback = navigationCallback;
        this.navigationKey = key;
        scheduleOrCancelBackgroundRelease();
    }

    private boolean isNavigationOwner() {
        return navigationKey == null || navigationKey.equals(player.getKey());
    }

    public void addPlayerCallback(PlayerCallback callback) {
        playerCallbacks.add(callback);
    }

    public void removePlayerCallback(PlayerCallback callback) {
        playerCallbacks.remove(callback);
        scheduleOrCancelBackgroundRelease();
    }

    public boolean hasPlayerCallback() {
        return !playerCallbacks.isEmpty();
    }

    public void dispatchPrev() {
        dispatchNavigate(NavigationCallback::onPrev, -1);
    }

    public void dispatchNext() {
        dispatchNavigate(NavigationCallback::onNext, 1);
    }

    private void dispatchNavigate(Consumer<NavigationCallback> action, int delta) {
        if (hasNavigationCallback() && isNavigationOwner()) dispatch(action);
        else navigateItem(delta);
    }

    public void dispatchStop() {
        if (player.getPlaybackState() == Player.STATE_IDLE) return;
        if (hasNavigationCallback() && isNavigationOwner()) dispatch(NavigationCallback::onStop);
        else {
            saveProgress();
            stopAndClear();
        }
    }

    public void dispatchRepeat() {
        player.setRepeatOne(!player.isRepeatOne());
    }

    public void dispatchReplay() {
        if (hasNavigationCallback() && isNavigationOwner()) dispatch(NavigationCallback::onReplay);
        else {
            player.seekTo(0);
            player.play();
        }
    }

    public void dispatchAudio() {
        dispatch(NavigationCallback::onAudio);
    }

    private void dispatch(Consumer<NavigationCallback> action) {
        NavigationCallback callback = navigationCallback;
        if (callback != null) App.post(() -> action.accept(callback));
    }

    private void navigateItem(int delta) {
        MediaItem current = player.getCurrentMediaItem();
        if (current == null) return;
        Task.submit(() -> {
            try {
                MediaItem next = BrowseTree.navigate(current.mediaId, delta);
                if (next == null || next.localConfiguration == null) return;
                Result result = BrowseTree.consumeBrowseResult(next.mediaId);
                if (result == null || !isRunning()) return;
                App.post(() -> startBrowse(next, result, 0));
            } catch (Exception ignored) {
            }
        });
    }

    private boolean isSameItem(MediaItem item) {
        if (item == null || item.localConfiguration == null) return false;
        return item.localConfiguration.uri.toString().equals(player.getUrl());
    }

    private void interceptItem(@NonNull MediaItem item, long startPositionMs) {
        if (isSameItem(item)) return;
        playViaManager(item, startPositionMs);
    }

    private void interceptItems(@NonNull List<MediaItem> items, int startIndex, long startPositionMs) {
        if (items.isEmpty()) return;
        int idx = (startIndex >= 0 && startIndex < items.size()) ? startIndex : 0;
        interceptItem(items.get(idx), startPositionMs);
    }

    private ForwardingPlayer wrap(Player base) {
        return new ForwardingPlayer(base) {
            @Override
            public void setMediaItem(@NonNull MediaItem item) {
                interceptItem(item, C.TIME_UNSET);
            }

            @Override
            public void setMediaItem(@NonNull MediaItem item, boolean resetPosition) {
                interceptItem(item, C.TIME_UNSET);
            }

            @Override
            public void setMediaItem(@NonNull MediaItem item, long startPositionMs) {
                interceptItem(item, startPositionMs);
            }

            @Override
            public void setMediaItems(@NonNull List<MediaItem> items) {
                interceptItems(items, 0, C.TIME_UNSET);
            }

            @Override
            public void setMediaItems(@NonNull List<MediaItem> items, boolean resetPosition) {
                interceptItems(items, 0, C.TIME_UNSET);
            }

            @Override
            public void setMediaItems(@NonNull List<MediaItem> items, int startIndex, long startPositionMs) {
                interceptItems(items, startIndex, startPositionMs);
            }

            @Override
            public void seekToPrevious() {
                dispatchPrev();
            }

            @Override
            public void seekToPreviousMediaItem() {
                dispatchPrev();
            }

            @Override
            public void seekToNext() {
                dispatchNext();
            }

            @Override
            public void seekToNextMediaItem() {
                dispatchNext();
            }

            @Override
            public void prepare() {
                if (player != null && player.isSuspended()) {
                    player.resumeFromBackground();
                    return;
                }
                if (player != null && base != player.getPlayer()) player.getPlayer().prepare();
                else super.prepare();
            }

            @Override
            public void play() {
                if (player != null && player.isSuspended()) {
                    player.resumeFromBackground();
                    return;
                }
                if (player != null && base != player.getPlayer()) player.play();
                else super.play();
            }

            @Override
            public void setPlayWhenReady(boolean playWhenReady) {
                if (playWhenReady && player != null && player.isSuspended()) {
                    player.resumeFromBackground();
                    return;
                }
                if (player != null && base != player.getPlayer()) player.getPlayer().setPlayWhenReady(playWhenReady);
                else super.setPlayWhenReady(playWhenReady);
            }

            @Override
            public void stop() {
                dispatchStop();
            }

            @NonNull
            @Override
            public Commands getAvailableCommands() {
                return super.getAvailableCommands().buildUpon().add(COMMAND_SEEK_TO_PREVIOUS).add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).add(COMMAND_SEEK_TO_NEXT).add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).add(COMMAND_SEEK_BACK).add(COMMAND_SEEK_FORWARD).add(COMMAND_STOP).add(COMMAND_SET_REPEAT_MODE).build();
            }
        };
    }

    private void playViaManager(MediaItem item, long startPositionMs) {
        if (item == null || item.localConfiguration == null) return;
        Result result = BrowseTree.consumeBrowseResult(item.mediaId);
        if (result != null) startBrowse(item, result, startPositionMs);
    }

    private void startBrowse(MediaItem item, Result result, long startPositionMs) {
        player.browse(PlaySpec.from(result, item.mediaId, item.mediaMetadata), startPositionMs);
    }

    @Override
    public void onPrepare() {
        playerCallbacks.forEach(PlayerCallback::onPrepare);
    }

    @Override
    public void onTracksChanged() {
        playerCallbacks.forEach(PlayerCallback::onTracksChanged);
    }

    @Override
    public void onDecodeChanged() {
        playerCallbacks.forEach(PlayerCallback::onDecodeChanged);
    }

    @Override
    public void onMediaOptionsChanged() {
        playerCallbacks.forEach(PlayerCallback::onMediaOptionsChanged);
    }

    @Override
    public void onError(String msg) {
        playerCallbacks.forEach(callback -> callback.onError(msg));
    }

    @Override
    public void onPlayerRebuild(Player newPlayer) {
        if (sessionPlayer != null) sessionPlayer.removeListener(listener);
        sessionPlayer = newPlayer;
        if (sessionPlayer != null) sessionPlayer.addListener(listener);
        if (session != null && newPlayer != null) session.setPlayer(wrap(newPlayer));
        playerCallbacks.forEach(callback -> callback.onPlayerRebuild(newPlayer));
        scheduleOrCancelBackgroundRelease();
    }

    @Override
    public void onDanmakuSourceChanged(Uri uri) {
        playerCallbacks.forEach(callback -> callback.onDanmakuSourceChanged(uri));
    }

    @Override
    public void onDanmakuConfigChanged(DanmakuConfig config) {
        playerCallbacks.forEach(callback -> callback.onDanmakuConfigChanged(config));
    }

    @Override
    public void onDanmakuEnabledChanged(boolean enabled) {
        playerCallbacks.forEach(callback -> callback.onDanmakuEnabledChanged(enabled));
    }

    @Override
    public void onDanmakuSent(String text) {
        playerCallbacks.forEach(callback -> callback.onDanmakuSent(text));
    }

    private final Player.Listener listener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_ENDED && !(hasNavigationCallback() && isNavigationOwner())) navigateItem(1);
            scheduleOrCancelBackgroundRelease();
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            scheduleOrCancelBackgroundRelease();
        }

        @Override
        public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            scheduleOrCancelBackgroundRelease();
        }

        @Override
        public void onRepeatModeChanged(int repeatMode) {
            if (session != null) session.setMediaButtonPreferences(ImmutableList.of(buildRepeatButton(), buildStopButton()));
        }
    };

    @NonNull
    @Override
    public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(@NonNull MediaLibrarySession session, @NonNull MediaSession.ControllerInfo browser, @Nullable MediaLibraryService.LibraryParams params) {
        return Futures.immediateFuture(LibraryResult.ofItem(BrowseTree.getRootItem(), params));
    }

    @NonNull
    @Override
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetChildren(@NonNull MediaLibrarySession session, @NonNull MediaSession.ControllerInfo browser, @NonNull String parentId, int page, int pageSize, @Nullable MediaLibraryService.LibraryParams params) {
        return Task.executor().submit(() -> LibraryResult.ofItemList(BrowseTree.getChildren(parentId, page, pageSize), params));
    }

    @NonNull
    @Override
    public ListenableFuture<LibraryResult<Void>> onSearch(@NonNull MediaLibrarySession session, @NonNull MediaSession.ControllerInfo browser, @NonNull String query, @Nullable MediaLibraryService.LibraryParams params) {
        Task.execute(() -> {
            ImmutableList<MediaItem> results = BrowseTree.search(query);
            App.post(() -> session.notifySearchResultChanged(browser, query, results.size(), params));
        });
        return Futures.immediateFuture(LibraryResult.ofVoid(params));
    }

    @NonNull
    @Override
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetSearchResult(@NonNull MediaLibrarySession session, @NonNull MediaSession.ControllerInfo browser, @NonNull String query, int page, int pageSize, @Nullable MediaLibraryService.LibraryParams params) {
        return Futures.immediateFuture(LibraryResult.ofItemList(BrowseTree.getSearchResult(query, page, pageSize), params));
    }

    @NonNull
    @Override
    public ListenableFuture<LibraryResult<MediaItem>> onGetItem(@NonNull MediaLibrarySession session, @NonNull MediaSession.ControllerInfo browser, @NonNull String mediaId) {
        return Task.executor().submit(() -> {
            MediaItem item = BrowseTree.getItem(mediaId);
            return item != null ? LibraryResult.ofItem(item, null) : LibraryResult.ofError(SessionError.ERROR_BAD_VALUE);
        });
    }

    @NonNull
    @Override
    public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onSetMediaItems(@NonNull MediaSession session, @NonNull MediaSession.ControllerInfo controller, @NonNull List<MediaItem> mediaItems, int startIndex, long startPositionMs) {
        saveProgress();
        return Task.executor().submit(() -> {
            List<MediaItem> resolved = mediaItems.stream().map(BrowseTree::resolveOrKeep).toList();
            int index = resolved.isEmpty() ? 0 : Math.clamp(startIndex, 0, resolved.size() - 1);
            long resumePositionMs = BrowseTree.consumeResumePosition();
            long positionMs = startPositionMs != C.TIME_UNSET ? startPositionMs : resumePositionMs;
            return new MediaSession.MediaItemsWithStartPosition(resolved, index, positionMs);
        });
    }

    public interface PlayerCallback {

        default void onPrepare() {
        }

        default void onTracksChanged() {
        }

        default void onDecodeChanged() {
        }

        default void onMediaOptionsChanged() {
        }

        default void onError(String msg) {
        }

        default void onPlayerRebuild(Player player) {
        }

        default void onDanmakuSourceChanged(Uri uri) {
        }

        default void onDanmakuConfigChanged(DanmakuConfig config) {
        }

        default void onDanmakuEnabledChanged(boolean enabled) {
        }

        default void onDanmakuSent(String text) {
        }
    }

    public interface NavigationCallback {

        default void onPrev() {
        }

        default void onNext() {
        }

        default void onStop() {
        }

        default void onReplay() {
        }

        default void onAudio() {
        }
    }

    public class LocalBinder extends Binder {

        public PlaybackService getService() {
            return PlaybackService.this;
        }
    }
}
