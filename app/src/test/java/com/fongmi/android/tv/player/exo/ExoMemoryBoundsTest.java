package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import androidx.media3.exoplayer.source.preload.DiskPreloadManager;
import androidx.media3.exoplayer.upstream.Allocation;
import androidx.media3.exoplayer.upstream.Allocator;

import com.fongmi.android.tv.setting.PreloadSetting;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class ExoMemoryBoundsTest {

    private static final long MB = 1024L * 1024L;
    private static final long GB = 1024L * MB;

    @Test
    public void loadControlUsesCarSafeBufferAndSizeLimits() {
        assertEquals(10_000, ExoUtil.BUFFER_MIN_MS);
        assertEquals(20_000, ExoUtil.BUFFER_MAX_MS);
        assertEquals(1_500, ExoUtil.BUFFER_FOR_PLAYBACK_MS);
        assertEquals(3_000, ExoUtil.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS);
        assertEquals(16 * MB, ExoUtil.TARGET_BUFFER_BYTES);
        assertEquals(0, ExoUtil.BACK_BUFFER_DURATION_MS);
        assertEquals(2560, ExoUtil.MAX_VIDEO_WIDTH);
        assertEquals(1440, ExoUtil.MAX_VIDEO_HEIGHT);

        DefaultLoadControl control = ExoUtil.buildLoadControl();
        assertEquals(0L, control.getBackBufferDurationUs(PlayerId.UNSET));
        assertFalse(control.retainBackBufferFromKeyframe(PlayerId.UNSET));

        control.onPrepared(PlayerId.UNSET);
        Timeline timeline = new SinglePeriodTimeline(
                60_000_000L,
                true,
                false,
                false,
                null,
                MediaItem.EMPTY
        );
        Object periodUid = timeline.getUidOfPeriod(0);
        MediaSource.MediaPeriodId periodId = new MediaSource.MediaPeriodId(periodUid);

        LoadControl.Parameters underMin = new LoadControl.Parameters(
                PlayerId.UNSET,
                timeline,
                periodId,
                0L,
                5_000_000L,
                1.0f,
                true,
                false,
                C.TIME_UNSET,
                C.TIME_UNSET
        );
        assertTrue(control.shouldContinueLoading(underMin));

        LoadControl.Parameters aboveMax = new LoadControl.Parameters(
                PlayerId.UNSET,
                timeline,
                periodId,
                0L,
                25_000_000L,
                1.0f,
                true,
                false,
                C.TIME_UNSET,
                C.TIME_UNSET
        );
        assertFalse(control.shouldContinueLoading(aboveMax));

        // Verify strict 16 MB targetBufferBytes stops loading even when buffered duration < minBufferMs
        Allocator allocator = control.getAllocator(PlayerId.UNSET);
        List<Allocation> allocations = new ArrayList<>();
        while (allocator.getTotalBytesAllocated() < ExoUtil.TARGET_BUFFER_BYTES) {
            allocations.add(allocator.allocate());
        }
        assertFalse(control.shouldContinueLoading(underMin));
        for (Allocation allocation : allocations) allocator.release(allocation);

        LoadControl.Parameters readyToStart = new LoadControl.Parameters(
                PlayerId.UNSET,
                timeline,
                periodId,
                0L,
                1_500_000L,
                1.0f,
                true,
                false,
                C.TIME_UNSET,
                C.TIME_UNSET
        );
        assertTrue(control.shouldStartPlayback(readyToStart));

        LoadControl.Parameters rebufferingTooShort = new LoadControl.Parameters(
                PlayerId.UNSET,
                timeline,
                periodId,
                0L,
                2_000_000L,
                1.0f,
                true,
                true,
                C.TIME_UNSET,
                C.TIME_UNSET
        );
        assertFalse(control.shouldStartPlayback(rebufferingTooShort));

        LoadControl.Parameters rebufferingReady = new LoadControl.Parameters(
                PlayerId.UNSET,
                timeline,
                periodId,
                0L,
                3_000_000L,
                1.0f,
                true,
                true,
                C.TIME_UNSET,
                C.TIME_UNSET
        );
        assertTrue(control.shouldStartPlayback(rebufferingReady));
        control.onReleased(PlayerId.UNSET);
    }

    @Test
    public void preloadSettingClampsAndMatchesSliderSteps() {
        assertEquals(1, PreloadSetting.MIN_THREADS);
        assertEquals(2, PreloadSetting.DEFAULT_THREADS);
        assertEquals(3, PreloadSetting.MAX_THREADS);
        assertEquals(0, (PreloadSetting.MAX_SIZE_MB - PreloadSetting.MIN_SIZE_MB) % PreloadSetting.STEP_SIZE_MB);
        assertEquals(0, (PreloadSetting.MAX_TIME_SECONDS - PreloadSetting.MIN_TIME_SECONDS) % PreloadSetting.STEP_TIME_SECONDS);

        assertEquals(1, PreloadSetting.clampThreads(0));
        assertEquals(2, PreloadSetting.clampThreads(2));
        assertEquals(3, PreloadSetting.clampThreads(10));

        assertEquals(128, PreloadSetting.clampSizeMb(16));
        assertEquals(256, PreloadSetting.clampSizeMb(250));
        assertEquals(512, PreloadSetting.clampSizeMb(4096));

        assertEquals(10, PreloadSetting.clampTimeSeconds(1));
        assertEquals(20, PreloadSetting.clampTimeSeconds(20));
        assertEquals(30, PreloadSetting.clampTimeSeconds(120));
    }

    @Test
    public void preCacheOptionsEnforceThreadAndDurationCaps() {
        DiskPreloadManager.Options high = PreCache.createOptions(120_000L, 10);
        assertEquals(30_000L, high.durationMs);
        assertEquals(3, high.maxThreads);

        DiskPreloadManager.Options low = PreCache.createOptions(0L, 0);
        assertEquals(10_000L, low.durationMs);
        assertEquals(1, low.maxThreads);

        DiskPreloadManager.Options mid = PreCache.createOptions(20_000L, 2);
        assertEquals(20_000L, mid.durationMs);
        assertEquals(2, mid.maxThreads);
    }

    @Test
    public void mediaSourceFactoryCacheNeverExceedsHardCapOrStorageBudget() {
        assertEquals(10, MediaSourceFactory.CACHE_SPACE_PERCENT);
        assertEquals(512 * MB, MediaSourceFactory.MAX_CACHE_BYTES);
        assertEquals(512 * MB, MediaSourceFactory.MIN_FREE_STORAGE_BYTES);

        // Large disk with huge legacy config -> capped at 512MB
        assertEquals(512 * MB, MediaSourceFactory.computeMaxCacheSize(50 * MB, 20 * GB, 4 * GB));

        // Large disk with 256MB configured -> respects 256MB
        assertEquals(256 * MB, MediaSourceFactory.computeMaxCacheSize(0L, 20 * GB, 256 * MB));

        // 1GB total space -> limited to 10% (100MB), never 80%
        assertEquals(100 * MB, MediaSourceFactory.computeMaxCacheSize(0L, 1000 * MB, 256 * MB));

        // Low disk below 512MB safety reserve -> 0 bytes
        assertEquals(0L, MediaSourceFactory.computeMaxCacheSize(100 * MB, 400 * MB, 256 * MB));

        // Negative & overflow edge cases
        assertEquals(0L, MediaSourceFactory.computeMaxCacheSize(-10L, -10L, 256 * MB));
        assertEquals(512 * MB, MediaSourceFactory.computeMaxCacheSize(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE));
    }
}
