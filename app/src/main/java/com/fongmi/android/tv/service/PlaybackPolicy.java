package com.fongmi.android.tv.service;

import androidx.media3.common.Player;

import java.util.concurrent.TimeUnit;

final class PlaybackPolicy {

    static final long BACKGROUND_RELEASE_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(2);

    private PlaybackPolicy() {
    }

    static boolean isActivelyPlaying(boolean playWhenReady, int playbackState) {
        return playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING);
    }

    static boolean shouldScheduleBackgroundRelease(
            boolean inBackground,
            boolean isActivelyPlaying,
            boolean isDecoderSuspended,
            boolean hasActiveClients) {
        if (!inBackground || isActivelyPlaying) return false;
        return !isDecoderSuspended || !hasActiveClients;
    }
}
