package com.fongmi.android.tv.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.Player;

import org.junit.Test;

import java.util.concurrent.TimeUnit;

public class PlaybackBackgroundPolicyTest {

    @Test
    public void timeoutIsWithinTwoToThreeMinuteCarWindow() {
        assertEquals(TimeUnit.MINUTES.toMillis(2), PlaybackPolicy.BACKGROUND_RELEASE_TIMEOUT_MS);
    }

    @Test
    public void activePlaybackDetectionMatchesMedia3States() {
        assertTrue(PlaybackPolicy.isActivelyPlaying(true, Player.STATE_READY));
        assertTrue(PlaybackPolicy.isActivelyPlaying(true, Player.STATE_BUFFERING));
        assertFalse(PlaybackPolicy.isActivelyPlaying(false, Player.STATE_READY));
        assertFalse(PlaybackPolicy.isActivelyPlaying(false, Player.STATE_BUFFERING));
        assertFalse(PlaybackPolicy.isActivelyPlaying(true, Player.STATE_IDLE));
        assertFalse(PlaybackPolicy.isActivelyPlaying(true, Player.STATE_ENDED));
    }

    @Test
    public void backgroundReleaseSchedulingCoversAllLifecycleStates() {
        // Foreground never schedules background decoder release
        assertFalse(PlaybackPolicy.shouldScheduleBackgroundRelease(false, false, false, true));
        assertFalse(PlaybackPolicy.shouldScheduleBackgroundRelease(false, false, false, false));

        // Background + active audio playback stays alive
        assertFalse(PlaybackPolicy.shouldScheduleBackgroundRelease(true, true, false, true));

        // Background + paused/idle + decoder active -> must schedule release
        assertTrue(PlaybackPolicy.shouldScheduleBackgroundRelease(true, false, false, true));
        assertTrue(PlaybackPolicy.shouldScheduleBackgroundRelease(true, false, false, false));

        // Already suspended with bound Activity -> stop scheduling redundant timers
        assertFalse(PlaybackPolicy.shouldScheduleBackgroundRelease(true, false, true, true));

        // Already suspended with NO clients -> schedule shutdown cleanup
        assertTrue(PlaybackPolicy.shouldScheduleBackgroundRelease(true, false, true, false));
    }
}
