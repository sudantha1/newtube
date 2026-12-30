package com.newtube.mobile.ui.shorts;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Intersperses horizontal {@link ShortsShelfVideo} shelves among regular videos on the Home feed
 * (modeled on Flow's {@code homeFeedRows} &amp; YouTube's Home layout):
 * <ul>
 *   <li>Always places shelves after complete grid rows ({@code columns} multiples) so multi-column
 *       tablet/landscape grids never develop empty holes.</li>
 *   <li>Places the first Shorts shelf right after the first full row of regular videos, then
 *       intersperses additional shelves every {@code SHELF_EVERY_ROWS} full rows while more Shorts
 *       remain (chunking up to {@code ITEMS_PER_SHELF} Shorts per shelf).</li>
 * </ul>
 */
public final class ShortsShelfInterleaver {
    /** Number of full regular-video rows before the first Shorts shelf (matches Flow). */
    public static final int FIRST_SHELF_AFTER_ROWS = 1;
    /** Number of full regular-video rows between subsequent Shorts shelves on Home. */
    public static final int SUBSEQUENT_SHELF_EVERY_ROWS = 5;
    /** Maximum Short cards per horizontal shelf before spilling into the next interspersed shelf. */
    public static final int ITEMS_PER_SHELF = 8;

    private ShortsShelfInterleaver() {
    }

    @NonNull
    public static List<Video> interleaveHome(@Nullable Context context,
                                             @NonNull List<Video> regularVideos,
                                             @NonNull List<Video> shortsPool,
                                             int columns,
                                             @NonNull String shelfTitle,
                                             boolean hideWatched) {
        if (shortsPool.isEmpty()) {
            return new ArrayList<>(regularVideos);
        }

        List<Video> eligibleShorts = filterEligible(context, shortsPool, hideWatched);
        if (eligibleShorts.isEmpty()) {
            return new ArrayList<>(regularVideos);
        }

        int safeCols = Math.max(1, columns);
        int firstShelfAt = FIRST_SHELF_AFTER_ROWS * safeCols;
        int step = SUBSEQUENT_SHELF_EVERY_ROWS * safeCols;

        List<Video> out = new ArrayList<>(regularVideos.size() + 4);
        int shortCursor = 0;
        int shelfIndex = 0;
        int nextShelfTrigger = Math.min(firstShelfAt, regularVideos.size());

        if (regularVideos.isEmpty()) {
            out.add(nextShelf(eligibleShorts, shortCursor, shelfIndex, shelfTitle));
            return out;
        }

        for (int i = 0; i < regularVideos.size(); i++) {
            out.add(regularVideos.get(i));
            int placed = i + 1;
            if (placed == nextShelfTrigger && shortCursor < eligibleShorts.size()) {
                ShortsShelfVideo shelf = nextShelf(eligibleShorts, shortCursor, shelfIndex, shelfTitle);
                out.add(shelf);
                shortCursor += shelf.shorts.size();
                shelfIndex++;
                nextShelfTrigger = placed + step;
            }
        }

        return out;
    }

    /**
     * Places a single horizontal Shorts shelf inline inside Search results (after top hoisted
     * channels and up to 2 initial video hits, matching YouTube &amp; Flow search layout).
     */
    @NonNull
    public static List<Video> interleaveSearch(@NonNull List<Video> regularResults,
                                               @NonNull List<Video> searchShorts,
                                               int columns,
                                               @NonNull String shelfTitle) {
        if (searchShorts.isEmpty()) {
            return new ArrayList<>(regularResults);
        }
        List<Video> deduped = filterEligible(null, searchShorts, false);
        if (deduped.isEmpty()) {
            return new ArrayList<>(regularResults);
        }

        ShortsShelfVideo shelf = new ShortsShelfVideo("search_0", shelfTitle, deduped, false, false);
        if (regularResults.isEmpty()) {
            List<Video> only = new ArrayList<>(1);
            only.add(shelf);
            return only;
        }

        int safeCols = Math.max(1, columns);
        // Count hoisted channel cards at top, then place shelf after first full row of videos.
        int channelCount = 0;
        while (channelCount < regularResults.size()) {
            Video v = regularResults.get(channelCount);
            if (v != null && v.isChannel() && !v.isPlaylistAsChannel()) {
                channelCount++;
            } else {
                break;
            }
        }
        int insertAt = Math.min(regularResults.size(), channelCount + Math.max(1, safeCols));
        List<Video> out = new ArrayList<>(regularResults.size() + 1);
        for (int i = 0; i < regularResults.size(); i++) {
            if (i == insertAt) {
                out.add(shelf);
            }
            out.add(regularResults.get(i));
        }
        if (insertAt >= regularResults.size()) {
            out.add(shelf);
        }
        return out;
    }

    @NonNull
    private static ShortsShelfVideo nextShelf(@NonNull List<Video> shorts, int start,
                                              int shelfIndex, @NonNull String title) {
        int end = Math.min(shorts.size(), start + ITEMS_PER_SHELF);
        return new ShortsShelfVideo("home_" + shelfIndex, title, shorts.subList(start, end), true, false);
    }

    @NonNull
    private static List<Video> filterEligible(@Nullable Context context,
                                              @NonNull List<Video> source,
                                              boolean hideWatched) {
        List<Video> result = new ArrayList<>(source.size());
        Set<String> seen = new HashSet<>();
        for (Video v : source) {
            if (v == null || v.videoId == null || !seen.add(v.videoId)) {
                continue;
            }
            if (hideWatched && ShortsWatchTracker.isWatched(context, v)) {
                continue;
            }
            result.add(v);
        }
        return result;
    }
}
