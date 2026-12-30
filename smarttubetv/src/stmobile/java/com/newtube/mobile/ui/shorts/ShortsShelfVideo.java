package com.newtube.mobile.ui.shorts;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lightweight {@link Video} subclass representing an inline horizontal Shorts shelf inside
 * {@link com.newtube.mobile.ui.browse.VideoCardAdapter} (Home, History, Subscriptions, Search).
 *
 * <p>Extending {@code Video} keeps {@code VideoCardAdapter}'s {@code ListAdapter<Video, ...>}
 * contract 100% compatible with every existing screen and test.</p>
 */
public final class ShortsShelfVideo extends Video {
    public final String shelfId;
    public final String shelfTitle;
    public final List<Video> shorts;
    public final boolean showSeeAll;
    public final boolean useRemoveAction;

    public ShortsShelfVideo(@NonNull String shelfId,
                            @NonNull String shelfTitle,
                            @NonNull List<Video> shorts,
                            boolean showSeeAll,
                            boolean useRemoveAction) {
        this.shelfId = shelfId;
        this.shelfTitle = shelfTitle;
        this.shorts = Collections.unmodifiableList(new ArrayList<>(shorts));
        this.showSeeAll = showSeeAll;
        this.useRemoveAction = useRemoveAction;
        this.videoId = "__shorts_shelf__" + shelfId;
        this.title = shelfTitle;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ShortsShelfVideo)) {
            return false;
        }
        ShortsShelfVideo other = (ShortsShelfVideo) obj;
        return shelfId.equals(other.shelfId);
    }

    @Override
    public int hashCode() {
        return shelfId.hashCode();
    }
}
