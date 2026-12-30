package com.newtube.mobile.ui.shorts;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;

/**
 * Thumbnail and metadata formatting helpers for portrait 9:16 Shorts cards and player posters.
 */
public final class ShortsThumbnails {
    private ShortsThumbnails() {
    }

    /**
     * Returns the best portrait 9:16 poster URL for a Short.
     * Prefers YouTube's native vertical poster ({@code oar2.jpg}, matching Flow's
     * {@code reelPosterUrl}), falling back to {@code cardImageUrl} or {@code hqdefault.jpg}.
     */
    @Nullable
    public static String posterUrl(@Nullable Video video) {
        if (video == null) {
            return null;
        }
        if (!TextUtils.isEmpty(video.cardImageUrl) && video.cardImageUrl.contains("oar2")) {
            return video.cardImageUrl;
        }
        if (!TextUtils.isEmpty(video.videoId)) {
            return "https://i.ytimg.com/vi/" + video.videoId + "/oar2.jpg";
        }
        return video.getCardImageUrl();
    }

    /** Fallback thumbnail URL if {@code oar2.jpg} returns 404 (e.g. square/legacy uploads). */
    @Nullable
    public static String fallbackUrl(@Nullable Video video) {
        if (video == null) {
            return null;
        }
        String card = video.getCardImageUrl();
        if (!TextUtils.isEmpty(card)) {
            return card;
        }
        if (!TextUtils.isEmpty(video.videoId)) {
            return "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
        }
        return null;
    }

    /** Extracts a concise subtitle (e.g. view count or channel name) for a Short card. */
    @NonNull
    public static String shortMeta(@Nullable Video video) {
        if (video == null) {
            return "";
        }
        CharSequence second = video.getSecondTitle();
        if (!TextUtils.isEmpty(second)) {
            return second.toString().trim();
        }
        String author = video.getAuthor();
        return author != null ? author.trim() : "";
    }
}
