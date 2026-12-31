package com.newtube.mobile.ui.shorts;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;

import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.liskovsoft.youtubeapi.videoinfo.V2.VideoInfoService;
import com.newtube.mobile.player.ShortsPlayerBridge;
import com.newtube.mobile.ui.playback.MiniPlayerBridge;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 3-slot {@link ExoPlayer} pool for vertical Shorts playback, modeled on Flow's
 * {@code ShortsPlayerPool}:
 * <ul>
 *   <li>Page {@code index} maps deterministically to {@code index % POOL_SIZE} (2 slots on
 *       low-RAM devices), keeping {@code current}, {@code current + 1}, and {@code current - 1}
 *       warm and ready to start on the first frame of a swipe.</li>
 *   <li>Strict ownership ({@code ownerIndex}, {@code ownerVideoId}) prevents recycled slots from
 *       receiving stale callbacks or commands.</li>
 *   <li>Format resolution + DASH/HLS {@link MediaSource} building run off the main thread with a
 *       small 24-entry LRU cache (20 min TTL) so swiping back is instant.</li>
 *   <li>Only the active slot requests audio focus; neighbor slots stay muted &amp; paused until
 *       activated, and activating a Short pauses any playing main mini-player.</li>
 * </ul>
 */
public final class ShortsPlayerPool {
    private static final int DEFAULT_POOL_SIZE = 3;
    private static final int LOW_RAM_POOL_SIZE = 2;
    private static final int FORMAT_CACHE_SIZE = 24;
    private static final long FORMAT_CACHE_TTL_MS = 20 * 60_000L;
    private static final int MAX_AUTO_RETRIES = 2;

    public interface SlotCallback {
        void onFirstFrameRendered(int index, @NonNull String videoId);
        void onBufferingChanged(int index, @NonNull String videoId, boolean buffering);
        void onPlayingChanged(int index, @NonNull String videoId, boolean playing);
        void onShortEnded(int index, @NonNull String videoId);
        void onShortLooped(int index, @NonNull String videoId);
        void onShortError(int index, @NonNull String videoId, @Nullable String message);
        void onFormatResolved(int index, @NonNull String videoId, @NonNull MediaItemFormatInfo formatInfo);
    }

    private static final class CachedFormat {
        final MediaItemFormatInfo info;
        final long fetchedAtMs;

        CachedFormat(MediaItemFormatInfo info, long fetchedAtMs) {
            this.info = info;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    private final class Slot {
        final int slotIndex;
        @Nullable ExoPlayer player;
        int ownerIndex = -1;
        @Nullable String ownerVideoId;
        @Nullable Video ownerVideo;
        boolean prepared;
        boolean firstFrameRendered;
        boolean isError;
        boolean resolving;
        int retries;
        volatile int generation;
        @Nullable PlayerView attachedView;
        @Nullable MediaItemFormatInfo formatInfo;

        final Player.Listener listener = new Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                if (ownerVideoId == null) {
                    return;
                }
                firstFrameRendered = true;
                if (mCallback != null) {
                    mCallback.onFirstFrameRendered(ownerIndex, ownerVideoId);
                }
            }

            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (ownerVideoId == null) {
                    return;
                }
                boolean buffering = playbackState == Player.STATE_BUFFERING;
                if (mCallback != null) {
                    mCallback.onBufferingChanged(ownerIndex, ownerVideoId, buffering);
                    if (playbackState == Player.STATE_ENDED && ownerIndex == mActiveIndex) {
                        mCallback.onShortEnded(ownerIndex, ownerVideoId);
                    }
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                if (ownerVideoId == null) {
                    return;
                }
                if (mCallback != null) {
                    mCallback.onPlayingChanged(ownerIndex, ownerVideoId, isPlaying);
                }
            }

            @Override
            public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition,
                                                @NonNull Player.PositionInfo newPosition,
                                                int reason) {
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                        && ownerVideoId != null && ownerIndex == mActiveIndex && mCallback != null) {
                    mCallback.onShortLooped(ownerIndex, ownerVideoId);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (ownerVideoId == null) {
                    return;
                }
                // Evict cached URLs in case googlevideo returned 403 / expired link.
                evictCachedFormat(ownerVideoId);
                if (retries < MAX_AUTO_RETRIES && ownerVideo != null) {
                    retries++;
                    if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                        refreshPlaybackRoute(ownerVideoId);
                    }
                    prepared = false;
                    player.stop();
                    player.clearMediaItems();
                    resolve(Slot.this, ownerIndex, ownerVideoId);
                    return;
                }
                isError = true;
                if (mCallback != null) {
                    // The raw codec / network text means nothing to the viewer.
                    mCallback.onShortError(ownerIndex, ownerVideoId, null);
                }
            }
        };

        Slot(int slotIndex) {
            this.slotIndex = slotIndex;
        }

        @NonNull
        ExoPlayer ensurePlayer(boolean handleAudioFocus) {
            if (player == null) {
                player = mBridge.createShortsPlayer(handleAudioFocus);
                mBridge.applyQuality(player, mQuality);
                player.addListener(listener);
            }
            return player;
        }

        void clear() {
            generation++;
            ownerIndex = -1;
            ownerVideoId = null;
            ownerVideo = null;
            prepared = false;
            firstFrameRendered = false;
            isError = false;
            resolving = false;
            retries = 0;
            formatInfo = null;
            if (attachedView != null) {
                attachedView.setPlayer(null);
                attachedView = null;
            }
            if (player != null) {
                player.setPlayWhenReady(false);
                player.stop();
                player.clearMediaItems();
            }
        }

        void release() {
            clear();
            if (player != null) {
                player.removeListener(listener);
                player.release();
                player = null;
            }
        }
    }

    private final Context mContext;
    private final ShortsPlayerBridge mBridge;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mResolveExecutor;
    private final Slot[] mSlots;
    private final boolean mLowRam;
    private final AtomicInteger mPoolGeneration = new AtomicInteger(0);

    // Shared by every pool and the startup prefetch, so an answer fetched once is reused.
    private static final Map<String, CachedFormat> sFormatCache = Collections.synchronizedMap(
            new LinkedHashMap<String, CachedFormat>(FORMAT_CACHE_SIZE + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedFormat> eldest) {
                    return size() > FORMAT_CACHE_SIZE;
                }
            });
    private static final Map<String, Object> sInFlightLocks = Collections.synchronizedMap(new HashMap<>());

    /** The bound page views, by page: a slot only takes the view of the page it owns. */
    private final Map<Integer, PlayerView> mViews = new HashMap<>();
    private boolean mAutoPlay;
    private int mQuality = ShortsPrefs.QUALITY_AUTO;

    @Nullable private SlotCallback mCallback;
    private int mActiveIndex = -1;
    @Nullable private String mActiveVideoId;
    private float mBaseSpeed = 1.0f;
    private float mBoostSpeed = -1f;
    private int mPlaybackMode = ShortsPrefs.MODE_LOOP;
    private boolean mReleased;

    public ShortsPlayerPool(@NonNull Context context) {
        mContext = context.getApplicationContext();
        mBridge = new ShortsPlayerBridge(mContext);
        mLowRam = isLowRamDevice(mContext);
        int poolSize = mLowRam ? LOW_RAM_POOL_SIZE : DEFAULT_POOL_SIZE;
        mSlots = new Slot[poolSize];
        for (int i = 0; i < poolSize; i++) {
            mSlots[i] = new Slot(i);
        }
        mResolveExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "ShortsMediaResolve");
            t.setDaemon(true);
            return t;
        });
    }

    public void setCallback(@Nullable SlotCallback callback) {
        mCallback = callback;
    }

    public void setPlaybackMode(int playbackMode) {
        mPlaybackMode = playbackMode;
        int repeatMode = playbackMode == ShortsPrefs.MODE_LOOP
                ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF;
        for (Slot slot : mSlots) {
            if (slot.player != null) {
                slot.player.setRepeatMode(repeatMode);
            }
        }
    }

    public void setQuality(int quality) {
        if (quality == mQuality) {
            return;
        }
        mQuality = quality;
        for (Slot slot : mSlots) {
            if (slot.player != null) {
                mBridge.applyQuality(slot.player, quality);
            }
        }
    }

    public void setBaseSpeed(float speed) {
        mBaseSpeed = Math.max(0.25f, Math.min(2.5f, speed));
        applySpeedToActive();
    }

    public void beginSpeedBoost(float boostSpeed) {
        mBoostSpeed = boostSpeed;
        applySpeedToActive();
    }

    public void endSpeedBoost() {
        mBoostSpeed = -1f;
        applySpeedToActive();
    }

    public boolean isSpeedBoosted() {
        return mBoostSpeed > 0f;
    }

    private void applySpeedToActive() {
        ExoPlayer active = getActivePlayer();
        if (active != null) {
            float effective = mBoostSpeed > 0f ? mBoostSpeed : mBaseSpeed;
            active.setPlaybackParameters(new PlaybackParameters(effective));
        }
    }

    /**
     * Activates {@code index} for immediate playback and preloads adjacent reels.
     */
    public void activate(int index, @NonNull List<Video> videos, boolean autoPlay) {
        if (mReleased || index < 0 || index >= videos.size()) {
            return;
        }
        Video activeVideo = videos.get(index);
        if (activeVideo == null || TextUtils.isEmpty(activeVideo.videoId)) {
            return;
        }

        // Pause any running main mini-player so audio streams never collide.
        if (autoPlay) {
            ExoPlayer mainPlayer = MiniPlayerBridge.getPlayer();
            if (mainPlayer != null && mainPlayer.isPlaying()) {
                mainPlayer.setPlayWhenReady(false);
            }
        }

        mActiveIndex = index;
        mActiveVideoId = activeVideo.videoId;
        mBoostSpeed = -1f;
        mAutoPlay = autoPlay;

        Slot activeSlot = slotFor(index);

        // Pause and disarm audio focus on all non-active slots.
        for (Slot slot : mSlots) {
            if (slot.player != null) {
                mBridge.setActive(slot.player, slot == activeSlot);
            }
            if (slot != activeSlot && slot.player != null) {
                slot.player.setPlayWhenReady(false);
                slot.player.setVolume(0f);
                slot.player.setAudioAttributes(
                        new AudioAttributes.Builder()
                                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                                .setUsage(C.USAGE_MEDIA)
                                .build(),
                        false);
            }
        }

        prepareSlot(activeSlot, index, activeVideo, true, autoPlay);
        preload(index, videos);
    }

    /** Warms the neighbours of {@code index} without touching the active Short. */
    public void preload(int index, @NonNull List<Video> videos) {
        if (mReleased || index < 0 || index >= videos.size()) {
            return;
        }
        Slot activeSlot = slotFor(index);

        // Preload immediate neighbors so the next swipe renders on frame 1.
        if (index + 1 < videos.size()) {
            Video next = videos.get(index + 1);
            if (next != null && !TextUtils.isEmpty(next.videoId)) {
                Slot nextSlot = slotFor(index + 1);
                if (nextSlot != activeSlot) {
                    prepareSlot(nextSlot, index + 1, next, false, false);
                }
            }
        }
        if (!mLowRam && index - 1 >= 0) {
            Video prev = videos.get(index - 1);
            if (prev != null && !TextUtils.isEmpty(prev.videoId)) {
                Slot prevSlot = slotFor(index - 1);
                if (prevSlot != activeSlot && prevSlot != slotFor(index + 1)) {
                    prepareSlot(prevSlot, index - 1, prev, false, false);
                }
            }
        }
        // Further ahead only the answer is needed (no player), so a fast swipe doesn't wait.
        for (int i = index + 2; i <= index + 3 && i < videos.size(); i++) {
            Video later = videos.get(i);
            if (later != null && !TextUtils.isEmpty(later.videoId)) {
                String videoId = later.videoId;
                mResolveExecutor.execute(() -> resolveFormatInfo(videoId, true));
            }
        }
    }

    /** Retry loading the active Short after a transient network or 403 error. */
    public void retry(int index, @NonNull Video video) {
        if (mReleased || TextUtils.isEmpty(video.videoId)) {
            return;
        }
        evictCachedFormat(video.videoId);
        Slot slot = slotFor(index);
        slot.clear();
        prepareSlot(slot, index, video, index == mActiveIndex, index == mActiveIndex);
    }

    private void prepareSlot(@NonNull Slot slot, int index, @NonNull Video video,
                             boolean isActive, boolean autoPlay) {
        String videoId = video.videoId;
        if (TextUtils.isEmpty(videoId)) {
            return;
        }

        boolean alreadyOwned = slot.ownerIndex == index && videoId.equals(slot.ownerVideoId) && !slot.isError;
        ExoPlayer player = slot.ensurePlayer(isActive);
        mBridge.setActive(player, isActive);
        int repeatMode = mPlaybackMode == ShortsPrefs.MODE_LOOP
                ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF;
        player.setRepeatMode(repeatMode);

        if (isActive) {
            player.setVolume(1f);
            player.setAudioAttributes(
                    new AudioAttributes.Builder()
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                            .setUsage(C.USAGE_MEDIA)
                            .build(),
                    true);
            float effective = mBoostSpeed > 0f ? mBoostSpeed : mBaseSpeed;
            player.setPlaybackParameters(new PlaybackParameters(effective));
        } else {
            player.setVolume(0f);
        }

        if (alreadyOwned && slot.prepared) {
            if (slot.attachedView != null && slot.attachedView.getPlayer() != player) {
                slot.attachedView.setPlayer(player);
            }
            if (isActive) {
                if (player.getPlaybackState() == Player.STATE_ENDED) {
                    player.seekTo(0);
                }
                player.setPlayWhenReady(autoPlay);
                if (slot.firstFrameRendered && mCallback != null) {
                    mCallback.onFirstFrameRendered(index, videoId);
                }
                if (slot.formatInfo != null && mCallback != null) {
                    mCallback.onFormatResolved(index, videoId, slot.formatInfo);
                }
            } else {
                player.setPlayWhenReady(false);
            }
            return;
        }

        if (!alreadyOwned) {
            slot.generation++;
            if (slot.attachedView != null) {
                slot.attachedView.setPlayer(null);
                slot.attachedView = null;
            }
            slot.ownerIndex = index;
            slot.ownerVideoId = videoId;
            slot.ownerVideo = video;
            slot.prepared = false;
            slot.firstFrameRendered = false;
            slot.isError = false;
            slot.resolving = false;
            slot.retries = 0;
            slot.formatInfo = null;
            player.setPlayWhenReady(false);
            player.stop();
            player.clearMediaItems();
            PlayerView view = mViews.get(index);
            if (view != null) {
                slot.attachedView = view;
                view.setPlayer(player);
            }
        }

        // A preload already on its way will start playing when it lands, if it is active by then.
        if (!slot.resolving) {
            resolve(slot, index, videoId);
        }
    }

    private void resolve(@NonNull Slot slot, int index, @NonNull String videoId) {
        slot.resolving = true;
        final int ticket = slot.generation;
        final int poolGen = mPoolGeneration.get();
        final boolean speculative = index != mActiveIndex;

        mResolveExecutor.execute(() -> {
            // Skip work for a page that was swiped past while this waited.
            if (mReleased || poolGen != mPoolGeneration.get() || slot.generation != ticket) {
                return;
            }
            MediaItemFormatInfo formatInfo = resolveFormatInfo(videoId, speculative);
            MediaSource source = formatInfo != null ? mBridge.buildSource(formatInfo) : null;
            mMainHandler.post(() -> {
                if (mReleased || poolGen != mPoolGeneration.get()
                        || slot.generation != ticket
                        || !videoId.equals(slot.ownerVideoId)) {
                    return;
                }
                slot.resolving = false;
                if (formatInfo == null || source == null) {
                    slot.isError = true;
                    if (mCallback != null) {
                        String reason = formatInfo != null && !TextUtils.isEmpty(formatInfo.getPlayabilityReason())
                                ? formatInfo.getPlayabilityReason() : null;
                        mCallback.onShortError(index, videoId, reason);
                    }
                    return;
                }
                slot.formatInfo = formatInfo;
                slot.prepared = true;
                ExoPlayer p = slot.ensurePlayer(index == mActiveIndex);
                p.setMediaSource(source);
                p.prepare();
                if (slot.attachedView != null) {
                    slot.attachedView.setPlayer(p);
                }
                if (mCallback != null) {
                    mCallback.onFormatResolved(index, videoId, formatInfo);
                }
                boolean nowActive = (index == mActiveIndex && videoId.equals(mActiveVideoId));
                if (nowActive) {
                    p.setVolume(1f);
                    p.setAudioAttributes(
                            new AudioAttributes.Builder()
                                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                                    .setUsage(C.USAGE_MEDIA)
                                    .build(),
                            true);
                    float eff = mBoostSpeed > 0f ? mBoostSpeed : mBaseSpeed;
                    p.setPlaybackParameters(new PlaybackParameters(eff));
                    p.setPlayWhenReady(mAutoPlay);
                } else {
                    p.setVolume(0f);
                    p.setPlayWhenReady(false);
                }
            });
        });
    }

    /** Fetches a Short's answer ahead of time (startup prefetch). Call off the main thread. */
    static void warm(@NonNull String videoId) {
        resolveFormatInfo(videoId, true);
    }

    private static void refreshPlaybackRoute(@NonNull String videoId) {
        try {
            VideoInfoService service = VideoInfoService.instance();
            service.anchorRouteToVideo(videoId);
            service.markCurrentPlaybackRouteForbidden();
            YouTubeServiceManager.instance().applyNoPlaybackFix();
        } catch (Throwable ignored) {
            // Best effort: the retry still asks for fresh links.
        }
    }

    @Nullable
    private static MediaItemFormatInfo resolveFormatInfo(@NonNull String videoId, boolean speculative) {
        CachedFormat cached = sFormatCache.get(videoId);
        if (cached != null && SystemClock.elapsedRealtime() - cached.fetchedAtMs < FORMAT_CACHE_TTL_MS) {
            return cached.info;
        }
        Object lock;
        synchronized (sInFlightLocks) {
            lock = sInFlightLocks.get(videoId);
            if (lock == null) {
                lock = new Object();
                sInFlightLocks.put(videoId, lock);
            }
        }
        synchronized (lock) {
            cached = sFormatCache.get(videoId);
            if (cached != null && SystemClock.elapsedRealtime() - cached.fetchedAtMs < FORMAT_CACHE_TTL_MS) {
                return cached.info;
            }
            try {
                MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();
                // A preload must not move the watched video's routing state.
                MediaItemFormatInfo info = speculative
                        ? service.getSpeculativeFormatInfo(videoId) : service.getFormatInfo(videoId);
                if (info != null && info.containsMedia() && !info.isUnplayable()) {
                    sFormatCache.put(videoId, new CachedFormat(info, SystemClock.elapsedRealtime()));
                }
                return info;
            } catch (Throwable e) {
                return null;
            } finally {
                sInFlightLocks.remove(videoId);
            }
        }
    }

    private void evictCachedFormat(@NonNull String videoId) {
        sFormatCache.remove(videoId);
    }

    public void attachView(int index, @NonNull String videoId, @NonNull PlayerView playerView) {
        if (mReleased || index < 0) {
            return;
        }
        detachView(playerView);
        mViews.put(index, playerView);
        Slot slot = slotFor(index);
        if (slot.ownerIndex == index && videoId.equals(slot.ownerVideoId) && slot.player != null) {
            if (slot.attachedView != null && slot.attachedView != playerView) {
                slot.attachedView.setPlayer(null);
            }
            slot.attachedView = playerView;
            playerView.setPlayer(slot.player);
            if (slot.firstFrameRendered && mCallback != null) {
                mCallback.onFirstFrameRendered(index, videoId);
            }
        } else {
            // The slot may be playing another page: leave its view alone.
            playerView.setPlayer(null);
        }
    }

    public void detachView(@NonNull PlayerView playerView) {
        mViews.values().removeIf(view -> view == playerView);
        for (Slot slot : mSlots) {
            if (slot.attachedView == playerView) {
                slot.attachedView.setPlayer(null);
                slot.attachedView = null;
            }
        }
    }

    public boolean hasRenderedFirstFrame(int index, @NonNull String videoId) {
        if (index < 0) {
            return false;
        }
        Slot slot = slotFor(index);
        return slot.ownerIndex == index && videoId.equals(slot.ownerVideoId) && slot.firstFrameRendered;
    }

    @Nullable
    public ExoPlayer getActivePlayer() {
        if (mReleased || mActiveIndex < 0) {
            return null;
        }
        Slot slot = slotFor(mActiveIndex);
        if (slot.ownerIndex == mActiveIndex && slot.player != null) {
            return slot.player;
        }
        return null;
    }

    /** Toggles play/pause on the active Short and returns the new {@code playWhenReady} state. */
    public boolean togglePlayPause() {
        ExoPlayer active = getActivePlayer();
        if (active == null) {
            return false;
        }
        if (active.getPlaybackState() == Player.STATE_ENDED) {
            active.seekTo(0);
            active.setPlayWhenReady(true);
            return true;
        }
        boolean next = !active.getPlayWhenReady();
        mAutoPlay = next;
        active.setPlayWhenReady(next);
        return next;
    }

    public void seekActiveTo(long positionMs) {
        ExoPlayer active = getActivePlayer();
        if (active != null) {
            active.seekTo(Math.max(0L, positionMs));
        }
    }

    public long getActivePositionMs() {
        ExoPlayer active = getActivePlayer();
        return active != null ? Math.max(0L, active.getCurrentPosition()) : 0L;
    }

    public long getActiveDurationMs() {
        ExoPlayer active = getActivePlayer();
        if (active == null) {
            return 0L;
        }
        long dur = active.getDuration();
        return dur != C.TIME_UNSET && dur > 0 ? dur : 0L;
    }

    public boolean isActivePlaying() {
        ExoPlayer active = getActivePlayer();
        return active != null && active.isPlaying();
    }

    public void pauseAll() {
        mAutoPlay = false;
        for (Slot slot : mSlots) {
            if (slot.player != null) {
                slot.player.setPlayWhenReady(false);
            }
        }
    }

    public void resumeActive() {
        mAutoPlay = true;
        ExoPlayer active = getActivePlayer();
        if (active != null) {
            active.setPlayWhenReady(true);
        }
    }

    public void clearAll() {
        mPoolGeneration.incrementAndGet();
        mActiveIndex = -1;
        mActiveVideoId = null;
        for (Slot slot : mSlots) {
            slot.clear();
        }
    }

    public void release() {
        if (mReleased) {
            return;
        }
        mReleased = true;
        mPoolGeneration.incrementAndGet();
        mCallback = null;
        for (Slot slot : mSlots) {
            slot.release();
        }
        mResolveExecutor.shutdownNow();
    }

    private Slot slotFor(int index) {
        return mSlots[Math.floorMod(index, mSlots.length)];
    }

    private static boolean isLowRamDevice(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        return am != null && am.isLowRamDevice();
    }
}
