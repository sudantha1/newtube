package com.newtube.mobile.ui.shorts;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Records Shorts watch progress to both local {@link VideoStateService} (with {@code isShorts = true}
 * preserved across restarts) and remote YouTube watch history (when watch history is enabled).
 *
 * <p>Modeled on Flow's {@code ShortsWatchHistory}: uses a monotonic 90% completion threshold so
 * re-watching or looping an already-completed Short keeps its watched state instead of resetting
 * progress back to a few percent.</p>
 */
public final class ShortsWatchTracker {
    /** Minimum playback time before touching history so accidental swipes do not pollute History. */
    public static final long MIN_TOUCH_MS = 1_500L;
    /** Progress fraction at or above which a Short is considered watched (90%, matching Flow). */
    public static final float COMPLETE_FRACTION = 0.90f;

    private static final Map<String, Float> sSessionPercent = Collections.synchronizedMap(new HashMap<>());

    private ShortsWatchTracker() {
    }

    /**
     * Records watch progress for {@code video}. Safe to call repeatedly during playback, on loop
     * wrap, on completion, or on swipe-away.
     */
    public static void recordProgress(@NonNull Context context, @Nullable Video video,
                                      long positionMs, long durationMs, boolean completed) {
        if (video == null || video.videoId == null || video.videoId.isEmpty()) {
            return;
        }
        if (!completed && positionMs < MIN_TOUCH_MS) {
            return;
        }

        long safeDuration = durationMs > 0 ? durationMs : Math.max(positionMs, 1_000L);
        long safePos = completed ? safeDuration : Math.max(0L, Math.min(positionMs, safeDuration));
        float fraction = safeDuration > 0 ? ((float) safePos / (float) safeDuration) : (completed ? 1f : 0f);
        if (completed || fraction >= COMPLETE_FRACTION) {
            safePos = safeDuration;
            fraction = 1f;
        }
        float percent = Math.min(100f, Math.max(0f, fraction * 100f));

        // Monotonic completion: never lower a Short that already reached >= 90%.
        Float prev = sSessionPercent.get(video.videoId);
        if (prev != null && prev >= COMPLETE_FRACTION * 100f && percent < prev) {
            percent = 100f;
            safePos = safeDuration;
        }
        sSessionPercent.put(video.videoId, percent);

        // Save locally into VideoStateService (so History tab always includes watched Shorts,
        // both signed-in and signed-out).
        try {
            VideoStateService stateService = VideoStateService.instance(context);
            if (stateService != null) {
                VideoStateService.State existing = stateService.getByVideoId(video.videoId);
                if (existing != null && existing.video != null
                        && existing.video.percentWatched >= COMPLETE_FRACTION * 100f
                        && percent < existing.video.percentWatched) {
                    percent = 100f;
                    safePos = safeDuration;
                }
                Video copy = Video.from(video);
                copy.isShorts = true;
                copy.percentWatched = percent;
                if (copy.cardImageUrl == null || copy.cardImageUrl.isEmpty()) {
                    copy.cardImageUrl = ShortsThumbnails.posterUrl(copy);
                }
                stateService.save(new VideoStateService.State(copy, safePos, safeDuration,
                        ShortsPrefs.instance(context).getPlaybackSpeed()));
            }
        } catch (Throwable ignored) {
            // Isolated unit tests may not have AppPrefs initialized.
        }

        // Report to YouTube server-side watch history when enabled.
        try {
            GeneralData generalData = GeneralData.instance(context);
            if (generalData != null && generalData.getHistoryState() != GeneralData.HISTORY_DISABLED) {
                MediaServiceManager.instance().updateHistory(video, safePos);
            }
        } catch (Throwable ignored) {
            // Best effort remote tracking.
        }
    }

    /** Returns true if {@code video} is known to have been watched (>= 90%). */
    public static boolean isWatched(@Nullable Context context, @Nullable Video video) {
        return getPercentWatched(context, video) >= COMPLETE_FRACTION * 100f;
    }

    /** Returns the highest known watched percentage (0..100) for {@code video}. */
    public static float getPercentWatched(@Nullable Context context, @Nullable Video video) {
        if (video == null || video.videoId == null) {
            return 0f;
        }
        float best = Math.max(0f, video.percentWatched);
        Float session = sSessionPercent.get(video.videoId);
        if (session != null && session > best) {
            best = session;
        }
        if (context != null) {
            try {
                VideoStateService stateService = VideoStateService.instance(context);
                if (stateService != null) {
                    VideoStateService.State state = stateService.getByVideoId(video.videoId);
                    if (state != null && state.video != null && state.video.percentWatched > best) {
                        best = state.video.percentWatched;
                    }
                }
            } catch (Throwable ignored) {
                // Unit test environment without AppPrefs.
            }
        }
        return Math.min(100f, best);
    }

    public static void clearSessionWatched() {
        sSessionPercent.clear();
    }
}
