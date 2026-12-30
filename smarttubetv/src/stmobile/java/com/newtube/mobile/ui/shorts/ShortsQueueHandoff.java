package com.newtube.mobile.ui.shorts;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory LRU queue handoff for launching {@link MobileShortsActivity} from a shelf or grid
 * (Home Shorts shelf, History Shorts row/grid, Search Shorts shelf/grid, Channel Shorts).
 *
 * <p>Modeled on Flow's {@code ShortsQueueHandoff}: preserves the entire shelf order (including
 * items before the tapped Short so the user can swipe backwards too) and optionally continues
 * seamlessly into the global Shorts feed once the shelf reaches its end.</p>
 */
public final class ShortsQueueHandoff {
    private static final int MAX_SNAPSHOTS = 6;
    private static final AtomicInteger NEXT_TOKEN = new AtomicInteger(1);

    private static final Map<Integer, Snapshot> SNAPSHOTS = new LinkedHashMap<Integer, Snapshot>(
            MAX_SNAPSHOTS + 1, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Snapshot> eldest) {
            return size() > MAX_SNAPSHOTS;
        }
    };

    public static final class Snapshot {
        public final List<Video> videos;
        public final int startIndex;
        @Nullable public final String sourceLabel;
        public final boolean continueIntoFeed;

        Snapshot(@NonNull List<Video> videos, int startIndex, @Nullable String sourceLabel,
                 boolean continueIntoFeed) {
            this.videos = videos;
            this.startIndex = startIndex;
            this.sourceLabel = sourceLabel;
            this.continueIntoFeed = continueIntoFeed;
        }
    }

    private ShortsQueueHandoff() {
    }

    /**
     * Stores a defensive copy of {@code shelf} starting at {@code tapped} and returns a token
     * to pass in the launch Intent.
     */
    public static synchronized int put(@NonNull List<Video> shelf, @NonNull Video tapped,
                                       @Nullable String sourceLabel, boolean continueIntoFeed) {
        List<Video> copy = new ArrayList<>(shelf.size());
        int startIndex = -1;
        for (Video item : shelf) {
            if (item == null || item.videoId == null) {
                continue;
            }
            if (startIndex < 0 && item.videoId.equals(tapped.videoId)) {
                startIndex = copy.size();
            }
            copy.add(item);
        }
        if (startIndex < 0 && tapped.videoId != null) {
            startIndex = 0;
            copy.add(0, tapped);
        }
        if (startIndex < 0) {
            startIndex = 0;
        }
        int token = NEXT_TOKEN.getAndIncrement();
        SNAPSHOTS.put(token, new Snapshot(copy, startIndex, sourceLabel, continueIntoFeed));
        return token;
    }

    @Nullable
    public static synchronized Snapshot get(int token) {
        return SNAPSHOTS.get(token);
    }

    public static synchronized void clearForTests() {
        SNAPSHOTS.clear();
    }
}
