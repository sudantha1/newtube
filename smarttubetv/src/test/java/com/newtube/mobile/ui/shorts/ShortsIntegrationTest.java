package com.newtube.mobile.ui.shorts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.newtube.mobile.ui.common.ShortsFilter;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class ShortsIntegrationTest {
    private Context mContext;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        ShortsQueueHandoff.clearForTests();
        ShortsWatchTracker.clearSessionWatched();
        ShortsPrefs prefs = ShortsPrefs.instance(mContext);
        prefs.setShortsEnabled(true);
        prefs.setShortsTabEnabled(true);
        prefs.setHomeShortsEnabled(true);
        prefs.setHistoryShortsEnabled(true);
        prefs.setSearchShortsEnabled(true);
        prefs.setSearchChipWhenHiddenEnabled(false);
        prefs.setVerticalPlayerEnabled(true);
        prefs.setPlaybackMode(ShortsPrefs.MODE_LOOP);
        prefs.setAutoScrollSeconds(ShortsPrefs.DEFAULT_AUTO_SCROLL_SEC);
        prefs.setPlaybackSpeed(1.0f);
        prefs.setUiMode(ShortsPrefs.UI_DEFAULT);
        prefs.setHideWatchedShortsEnabled(false);
    }

    @Test
    public void masterSwitchControlsEffectiveSurfaceFlagsWithSearchEscapeHatch() {
        ShortsPrefs prefs = ShortsPrefs.instance(mContext);
        assertTrue(prefs.effectiveShortsTabEnabled());
        assertTrue(prefs.effectiveHomeShortsEnabled());
        assertTrue(prefs.effectiveHistoryShortsEnabled());
        assertTrue(prefs.effectiveSearchMixedShortsEnabled());
        assertTrue(prefs.effectiveSearchShortsChipEnabled());
        assertTrue(prefs.effectiveVerticalPlayerEnabled());

        prefs.setShortsEnabled(false);
        assertFalse(prefs.effectiveShortsTabEnabled());
        assertFalse(prefs.effectiveHomeShortsEnabled());
        assertFalse(prefs.effectiveHistoryShortsEnabled());
        assertFalse(prefs.effectiveSearchMixedShortsEnabled());
        assertFalse(prefs.effectiveSearchShortsChipEnabled());
        assertFalse(prefs.effectiveVerticalPlayerEnabled());

        // Escape hatch: keep Search Shorts chip even when master Shorts switch is off.
        prefs.setSearchChipWhenHiddenEnabled(true);
        assertFalse(prefs.effectiveSearchMixedShortsEnabled());
        assertTrue(prefs.effectiveSearchShortsChipEnabled());
    }

    @Test
    public void prefsClampPlaybackBoundsSafely() {
        ShortsPrefs prefs = ShortsPrefs.instance(mContext);
        prefs.setAutoScrollSeconds(1);
        assertEquals(ShortsPrefs.MIN_AUTO_SCROLL_SEC, prefs.getAutoScrollSeconds());
        prefs.setAutoScrollSeconds(99);
        assertEquals(ShortsPrefs.MAX_AUTO_SCROLL_SEC, prefs.getAutoScrollSeconds());

        prefs.setPlaybackSpeed(0.1f);
        assertEquals(0.25f, prefs.getPlaybackSpeed(), 0.001f);
        prefs.setPlaybackSpeed(5.0f);
        assertEquals(2.5f, prefs.getPlaybackSpeed(), 0.001f);
    }

    @Test
    public void homeInterleaverPlacesMultipleShelvesOnCompleteRows() {
        List<Video> regular = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            regular.add(makeVideo("v" + i, false));
        }
        List<Video> shorts = new ArrayList<>();
        for (int i = 0; i < 18; i++) {
            shorts.add(makeVideo("s" + i, true));
        }

        // Portrait (1 column): shelf 0 after video 0 (index 1), shelf 1 after 5 more videos (index 7),
        // shelf 2 after 5 more videos (index 13).
        List<Video> interleaved = ShortsShelfInterleaver.interleaveHome(
                mContext, regular, shorts, 1, "Shorts", false);

        assertTrue(interleaved.get(1) instanceof ShortsShelfVideo);
        ShortsShelfVideo first = (ShortsShelfVideo) interleaved.get(1);
        assertEquals(ShortsShelfInterleaver.ITEMS_PER_SHELF, first.shorts.size());
        assertTrue(first.showSeeAll);

        assertTrue(interleaved.get(7) instanceof ShortsShelfVideo);
        ShortsShelfVideo second = (ShortsShelfVideo) interleaved.get(7);
        assertEquals(ShortsShelfInterleaver.ITEMS_PER_SHELF, second.shorts.size());

        assertTrue(interleaved.get(13) instanceof ShortsShelfVideo);
        ShortsShelfVideo third = (ShortsShelfVideo) interleaved.get(13);
        assertEquals(2, third.shorts.size());

        // 2-column grid: first shelf waits until 2 regular videos complete row 1.
        List<Video> twoCol = ShortsShelfInterleaver.interleaveHome(
                mContext, regular, shorts, 2, "Shorts", false);
        assertFalse(twoCol.get(1) instanceof ShortsShelfVideo);
        assertTrue(twoCol.get(2) instanceof ShortsShelfVideo);
    }

    @Test
    public void searchInterleaverPlacesShelfAfterHoistedChannelAndFirstVideo() {
        Video channel = new Video();
        channel.channelId = "UC123";
        channel.title = "Creator";
        channel.itemType = MediaItem.TYPE_CHANNEL;

        List<Video> results = Arrays.asList(channel, makeVideo("v1", false), makeVideo("v2", false));
        List<Video> shorts = Arrays.asList(makeVideo("s1", true), makeVideo("s2", true));

        List<Video> merged = ShortsShelfInterleaver.interleaveSearch(results, shorts, 1, "Shorts");
        assertEquals(4, merged.size());
        assertEquals(channel, merged.get(0));
        assertEquals("v1", merged.get(1).videoId);
        assertTrue(merged.get(2) instanceof ShortsShelfVideo);
        assertEquals(2, ((ShortsShelfVideo) merged.get(2)).shorts.size());
        assertEquals("v2", merged.get(3).videoId);
    }

    @Test
    public void queueHandoffPreservesShelfOrderForBackwardSwiping() {
        Video s0 = makeVideo("s0", true);
        Video s1 = makeVideo("s1", true);
        Video s2 = makeVideo("s2", true);
        int token = ShortsQueueHandoff.put(Arrays.asList(s0, s1, s2), s2, "Home", true);

        ShortsQueueHandoff.Snapshot snap = ShortsQueueHandoff.get(token);
        assertNotNull(snap);
        assertEquals(3, snap.videos.size());
        assertEquals(2, snap.startIndex);
        assertEquals("s0", snap.videos.get(0).videoId);
        assertEquals("Home", snap.sourceLabel);
        assertTrue(snap.continueIntoFeed);
    }

    @Test
    public void watchTrackerUsesMonotonicCompletionThreshold() {
        Video s = makeVideo("short_watch_1", true);
        // Too short (< 1.5s): ignored.
        ShortsWatchTracker.recordProgress(mContext, s, 500L, 15_000L, false);
        assertEquals(0f, ShortsWatchTracker.getPercentWatched(null, s), 0.1f);

        // 50% watched: recorded, not yet complete.
        ShortsWatchTracker.recordProgress(mContext, s, 7_500L, 15_000L, false);
        assertEquals(50f, ShortsWatchTracker.getPercentWatched(null, s), 0.5f);
        assertFalse(ShortsWatchTracker.isWatched(null, s));

        // 92% watched (>= 90%): promoted to 100% watched.
        ShortsWatchTracker.recordProgress(mContext, s, 13_800L, 15_000L, false);
        assertEquals(100f, ShortsWatchTracker.getPercentWatched(null, s), 0.1f);
        assertTrue(ShortsWatchTracker.isWatched(null, s));

        // Rewatching from early position must NOT drop monotonic 100% watched state.
        ShortsWatchTracker.recordProgress(mContext, s, 2_000L, 15_000L, false);
        assertEquals(100f, ShortsWatchTracker.getPercentWatched(null, s), 0.1f);
        assertTrue(ShortsWatchTracker.isWatched(null, s));
    }

    @Test
    public void videoSerializationPreservesIsShortsFlag() {
        Video shortVideo = makeVideo("abc123", true);
        shortVideo.title = "Funny Short";
        String serialized = shortVideo.toString();

        Video restored = Video.fromString(serialized);
        assertNotNull(restored);
        assertEquals("abc123", restored.videoId);
        assertEquals("Funny Short", restored.title);
        assertTrue(restored.isShorts);

        Video regular = makeVideo("reg456", false);
        Video restoredRegular = Video.fromString(regular.toString());
        assertNotNull(restoredRegular);
        assertFalse(restoredRegular.isShorts);
    }

    @Test
    public void shortsFilterPartitionsRegularAndShortsCleanly() {
        Video r1 = makeVideo("r1", false);
        Video s1 = makeVideo("s1", true);
        Video r2 = makeVideo("r2", false);
        Video s2 = makeVideo("s2", true);

        List<Video> regular = new ArrayList<>();
        List<Video> shorts = new ArrayList<>();
        ShortsFilter.partition(Arrays.asList(r1, s1, r2, s2), regular, shorts);

        assertEquals(Arrays.asList(r1, r2), regular);
        assertEquals(Arrays.asList(s1, s2), shorts);
        assertEquals(Arrays.asList(s1, s2), ShortsFilter.onlyShorts(Arrays.asList(r1, s1, r2, s2)));
    }

    private static Video makeVideo(String id, boolean isShorts) {
        Video v = new Video();
        v.videoId = id;
        v.title = "Title " + id;
        v.isShorts = isShorts;
        return v;
    }
}
