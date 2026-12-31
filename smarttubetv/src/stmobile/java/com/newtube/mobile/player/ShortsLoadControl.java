package com.newtube.mobile.player;

import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;

/**
 * A neighbour Short only buffers enough to start instantly, so it never competes with the one on
 * screen for bandwidth. The active Short gets the delegate's full buffer.
 */
final class ShortsLoadControl implements LoadControl {
    private static final long INACTIVE_BUFFER_US = 2_500_000L;

    private final LoadControl mDelegate;
    private volatile boolean mActive;

    ShortsLoadControl(LoadControl delegate) {
        mDelegate = delegate;
    }

    void setActive(boolean active) {
        mActive = active;
    }

    @Override
    public boolean shouldContinueLoading(Parameters parameters) {
        boolean delegateContinues = mDelegate.shouldContinueLoading(parameters);
        return delegateContinues && (mActive || parameters.bufferedDurationUs < INACTIVE_BUFFER_US);
    }

    @Override
    public void onPrepared(PlayerId playerId) {
        mDelegate.onPrepared(playerId);
    }

    @Override
    public void onTracksSelected(Parameters parameters, TrackGroupArray trackGroups,
            ExoTrackSelection[] trackSelections) {
        mDelegate.onTracksSelected(parameters, trackGroups, trackSelections);
    }

    @Override
    public void onStopped(PlayerId playerId) {
        mDelegate.onStopped(playerId);
    }

    @Override
    public void onReleased(PlayerId playerId) {
        mDelegate.onReleased(playerId);
    }

    @Override
    public Allocator getAllocator(PlayerId playerId) {
        return mDelegate.getAllocator(playerId);
    }

    @Override
    public long getBackBufferDurationUs(PlayerId playerId) {
        return mDelegate.getBackBufferDurationUs(playerId);
    }

    @Override
    public boolean retainBackBufferFromKeyframe(PlayerId playerId) {
        return mDelegate.retainBackBufferFromKeyframe(playerId);
    }

    @Override
    public boolean shouldStartPlayback(Parameters parameters) {
        return mDelegate.shouldStartPlayback(parameters);
    }

    @Override
    public boolean shouldContinuePreloading(PlayerId playerId, Timeline timeline,
            MediaSource.MediaPeriodId mediaPeriodId, long bufferedDurationUs) {
        return mDelegate.shouldContinuePreloading(playerId, timeline, mediaPeriodId,
                bufferedDurationUs);
    }
}
