package com.newtube.mobile.ui.shorts;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.reactivex.rxjava3.core.Observable;

/**
 * Makes the Shorts tab open straight into a video: the feed and the first Short's links are
 * fetched when the app starts, and the Shorts not reached last time are kept on disk.
 */
public final class ShortsStartup {
    private static final String PREFS_NAME = "newtube_shorts_startup";
    private static final String KEY_SNAPSHOT = "snapshot";
    private static final int SNAPSHOT_SIZE = 8;

    @Nullable private static Observable<MediaGroup> sPrefetched;

    private static final int METADATA_CACHE_SIZE = 32;
    // Main thread only.
    private static final Map<String, Observable<MediaItemMetadata>> sMetadata =
            new LinkedHashMap<String, Observable<MediaItemMetadata>>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Observable<MediaItemMetadata>> eldest) {
                    return size() > METADATA_CACHE_SIZE;
                }
            };

    private ShortsStartup() {
    }

    /** Main thread. */
    public static void prefetch(@NonNull Context context) {
        Observable<MediaGroup> feed = YouTubeServiceManager.instance().getContentService()
                .getShortsObserve()
                .cache();
        sPrefetched = feed;
        List<Video> saved = snapshot(context);
        String savedId = saved.isEmpty() ? null : saved.get(0).videoId;
        for (int i = 0; i < saved.size() && i < 3; i++) {
            warmMetadata(saved.get(i).videoId);
        }
        if (savedId != null) {
            new Thread(() -> ShortsPlayerPool.warm(savedId), "ShortsWarm").start();
        }
        RxHelper.execute(feed, group -> {
            List<MediaItem> items = group != null ? group.getMediaItems() : null;
            if (savedId == null && items != null && !items.isEmpty()) {
                String firstId = items.get(0).getVideoId();
                if (!TextUtils.isEmpty(firstId)) {
                    warmMetadata(firstId);
                    new Thread(() -> ShortsPlayerPool.warm(firstId), "ShortsWarm").start();
                }
            }
        }, error -> {
            // The tab asks again by itself.
        });
    }

    /** One shared request per Short for its counts and channel; a failed one is asked again. */
    @NonNull
    static Observable<MediaItemMetadata> metadata(@NonNull String videoId) {
        Observable<MediaItemMetadata> cached = sMetadata.get(videoId);
        if (cached == null) {
            cached = YouTubeServiceManager.instance().getMediaItemService()
                    .getMetadataObserve(videoId)
                    .doOnError(error -> forget(videoId))
                    .cache();
            sMetadata.put(videoId, cached);
        }
        return cached;
    }

    private static void forget(String videoId) {
        new Handler(Looper.getMainLooper()).post(() -> sMetadata.remove(videoId));
    }

    static void clearMetadata() {
        sMetadata.clear();
    }

    /** Starts the request so the counts are there before the Short is. */
    private static void warmMetadata(String videoId) {
        RxHelper.execute(metadata(videoId), metadata -> { }, error -> { });
    }

    /** The startup request (once), or a new one. A failed startup request is asked again. */
    @NonNull
    static Observable<MediaGroup> feed() {
        Observable<MediaGroup> fresh = YouTubeServiceManager.instance().getContentService().getShortsObserve();
        Observable<MediaGroup> prefetched = sPrefetched;
        sPrefetched = null;
        return prefetched != null ? prefetched.onErrorResumeWith(fresh) : fresh;
    }

    static void saveSnapshot(@NonNull Context context, @NonNull List<Video> videos) {
        JSONArray array = new JSONArray();
        for (Video video : videos) {
            if (array.length() >= SNAPSHOT_SIZE) {
                break;
            }
            try {
                array.put(new JSONObject()
                        .put("id", video.videoId)
                        .put("title", video.title)
                        .put("author", video.author)
                        .put("channel", video.channelId));
            } catch (JSONException ignored) {
                // Skip this one.
            }
        }
        prefs(context).edit().putString(KEY_SNAPSHOT, array.toString()).apply();
    }

    @NonNull
    static List<Video> snapshot(@NonNull Context context) {
        List<Video> videos = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs(context).getString(KEY_SNAPSHOT, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                Video video = new Video();
                video.videoId = item.getString("id");
                video.title = item.has("title") ? item.getString("title") : null;
                video.author = item.has("author") ? item.getString("author") : null;
                video.channelId = item.has("channel") ? item.getString("channel") : null;
                video.isShorts = true;
                videos.add(video);
            }
        } catch (JSONException ignored) {
            // A damaged snapshot only means waiting for the network once.
        }
        return videos;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
