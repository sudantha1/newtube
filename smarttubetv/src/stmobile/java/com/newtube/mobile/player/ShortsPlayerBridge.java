package com.newtube.mobile.player;

import android.content.Context;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Package-local bridge inside {@code com.newtube.mobile.player} so the Shorts vertical player pool
 * reuses NewTube's battle-tested {@link Media3SourceFactory} (Cronet + OkHttp failover,
 * {@link Media3PlayerCache}, shared {@link StartupBandwidthMeter}, DASH/HLS/SABR/progressive
 * support, and {@link ReadinessGate}) without altering the main player's code path.
 */
public final class ShortsPlayerBridge {
    private static final int SHORTS_MIN_BUFFER_MS = 8_000;
    private static final int SHORTS_MAX_BUFFER_MS = 20_000;
    private static final int SHORTS_START_BUFFER_MS = 350;
    private static final int SHORTS_REBUFFER_MS = 1_000;
    private static final int SHORTS_BACK_BUFFER_MS = 5_000;
    private static final int SHORTS_MAX_DIMENSION_PX = 1920;

    private final Context mContext;
    private final Media3SourceFactory mSourceFactory;
    private final Map<ExoPlayer, ShortsLoadControl> mLoadControls = new WeakHashMap<>();

    public ShortsPlayerBridge(@NonNull Context context) {
        mContext = context.getApplicationContext();
        mSourceFactory = new Media3SourceFactory(mContext);
    }

    /**
     * Creates a lean {@link ExoPlayer} configured for short-form vertical reels (fast 350 ms first
     * frame, small 20 s buffer ceiling so 3 pooled slots stay memory-friendly).
     */
    @NonNull
    public ExoPlayer createShortsPlayer(boolean handleAudioFocus) {
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(
                mContext, new AdaptiveTrackSelection.Factory());
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setExceedVideoConstraintsIfNecessary(true));

        ShortsLoadControl loadControl = new ShortsLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        SHORTS_MIN_BUFFER_MS,
                        SHORTS_MAX_BUFFER_MS,
                        SHORTS_START_BUFFER_MS,
                        SHORTS_REBUFFER_MS)
                .setBackBuffer(SHORTS_BACK_BUFFER_MS, true)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build());

        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(mContext)
                .setEnableDecoderFallback(true);

        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(C.USAGE_MEDIA)
                .build();

        ExoPlayer player = new ExoPlayer.Builder(mContext, renderersFactory)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .setBandwidthMeter(mSourceFactory.getBandwidthMeter())
                .build();
        mLoadControls.put(player, loadControl);
        applyQuality(player, 0);
        player.setAudioAttributes(audioAttributes, handleAudioFocus);
        player.setHandleAudioBecomingNoisy(true);
        return player;
    }

    /** Only the active player buffers ahead; neighbours hold a couple of seconds. */
    public void setActive(@NonNull ExoPlayer player, boolean active) {
        ShortsLoadControl loadControl = mLoadControls.get(player);
        if (loadControl != null) {
            loadControl.setActive(active);
        }
    }

    /**
     * Applies the Shorts quality choice: 0 adapts to the network, otherwise the best rung up to
     * that short side. H.264 is preferred: it is hardware decoded everywhere and never HDR (some
     * phones claim VP9.2 HDR support and then fail in the decoder).
     */
    public void applyQuality(@NonNull ExoPlayer player, int quality) {
        // Shorts are usually 9:16, so cap the long side; this also fits square and wide clips.
        int longSide = quality > 0 ? quality * 16 / 9 + 1 : SHORTS_MAX_DIMENSION_PX;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
                .clearViewportSizeConstraints()
                .setMaxVideoSize(longSide, longSide)
                .setForceHighestSupportedBitrate(quality > 0)
                .build());
    }

    /**
     * Builds a playable Media3 {@link MediaSource} from InnerTube's {@link MediaItemFormatInfo}.
     * Must be called off the main thread (DASH MPD generation & parsing).
     */
    @Nullable
    public MediaSource buildSource(@Nullable MediaItemFormatInfo formatInfo) {
        if (formatInfo == null) {
            return null;
        }
        ReadinessGate gate = ReadinessGate.forAnswer(formatInfo);
        if (formatInfo.containsDashFormats()) {
            MediaSource dash = mSourceFactory.fromDashFormatInfo(formatInfo);
            if (dash != null) {
                return dash;
            }
        }
        if (formatInfo.containsHlsUrl() && !TextUtils.isEmpty(formatInfo.getHlsManifestUrl())) {
            return mSourceFactory.fromHlsPlaylist(formatInfo.getHlsManifestUrl(), gate);
        }
        if (formatInfo.isSabrVodEligible()) {
            try {
                MediaSource sabr = mSourceFactory.fromSabrFormatInfo(formatInfo);
                if (sabr != null) {
                    return sabr;
                }
            } catch (Throwable ignored) {
                // Fall through to URL list if SABR adaptation is unavailable.
            }
        }
        if (formatInfo.containsUrlFormats()) {
            MediaSource url = mSourceFactory.fromUrlList(formatInfo.createUrlList(), gate);
            if (url != null) {
                return url;
            }
        }
        if (formatInfo.containsDashUrl() && !TextUtils.isEmpty(formatInfo.getDashManifestUrl())) {
            return mSourceFactory.fromDashManifestUrl(formatInfo.getDashManifestUrl());
        }
        return null;
    }
}
