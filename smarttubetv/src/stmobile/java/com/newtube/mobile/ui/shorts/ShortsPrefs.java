package com.newtube.mobile.ui.shorts;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import com.liskovsoft.youtubeapi.service.internal.MediaServiceData;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Preferences for NewTube Shorts (modeled on Flow's Shorts settings):
 * master enable switch, per-surface visibility (Shorts tab, Home shelves, History, Search,
 * Subscriptions/Channels), Search escape hatch when globally off, vertical player behavior
 * (loop / auto-next / auto-interval, speed, UI mode, continue into feed, background play),
 * and watched-Shorts filtering.
 *
 * <p>Synchronizes {@link MediaServiceData}'s {@code CONTENT_SHORTS_*} flags whenever preferences
 * change (and at startup via {@link #syncMediaServiceData(Context)}), so InnerTube feeds return
 * Shorts whenever enabled.</p>
 */
public final class ShortsPrefs {
    private static final String PREFS_NAME = "newtube_shorts";

    private static final String KEY_SHORTS_ENABLED = "shorts_enabled";
    private static final String KEY_SHORTS_TAB = "shorts_tab";
    private static final String KEY_HOME_SHELVES = "home_shelves";
    private static final String KEY_HISTORY_SHORTS = "history_shorts";
    private static final String KEY_SEARCH_SHORTS = "search_shorts";
    private static final String KEY_SUBSCRIPTIONS_SHORTS = "subscriptions_shorts";
    private static final String KEY_CHANNEL_SHORTS = "channel_shorts";
    private static final String KEY_SEARCH_CHIP_WHEN_HIDDEN = "search_chip_when_hidden";
    private static final String KEY_VERTICAL_PLAYER = "vertical_player";
    private static final String KEY_PLAYBACK_MODE = "playback_mode";
    private static final String KEY_AUTO_SCROLL_SEC = "auto_scroll_sec";
    private static final String KEY_PLAYBACK_SPEED = "playback_speed";
    private static final String KEY_CONTINUE_INTO_FEED = "continue_into_feed";
    private static final String KEY_UI_MODE = "ui_mode";
    private static final String KEY_BACKGROUND_PLAY = "background_play";
    private static final String KEY_HIDE_WATCHED = "hide_watched";
    private static final String KEY_QUALITY = "quality";

    /** Let the player follow the network speed. */
    public static final int QUALITY_AUTO = 0;

    /** Repeat the current Short endlessly (default, YouTube / Flow style). */
    public static final int MODE_LOOP = 0;
    /** Automatically scroll to the next Short when the current one finishes. */
    public static final int MODE_AUTO_NEXT = 1;
    /** Automatically scroll after a fixed number of seconds (or at end if shorter). */
    public static final int MODE_AUTO_INTERVAL = 2;

    /** Full labeled action rail and subscribe button. */
    public static final int UI_DEFAULT = 0;
    /** Compact icon-only action rail without text labels. */
    public static final int UI_MINIMAL = 1;
    /** Immersive: hide overlays until tapped, then auto-hide after a short delay. */
    public static final int UI_IMMERSIVE = 2;

    public static final int MIN_AUTO_SCROLL_SEC = 5;
    public static final int MAX_AUTO_SCROLL_SEC = 20;
    public static final int DEFAULT_AUTO_SCROLL_SEC = 10;

    public interface Listener {
        void onShortsPrefsChanged();
    }

    private static volatile ShortsPrefs sInstance;

    private final Context mContext;
    private final SharedPreferences mPrefs;
    private final List<WeakReference<Listener>> mListeners = new CopyOnWriteArrayList<>();

    private ShortsPrefs(@NonNull Context context) {
        mContext = context.getApplicationContext();
        mPrefs = mContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @NonNull
    public static ShortsPrefs instance(@NonNull Context context) {
        ShortsPrefs local = sInstance;
        if (local == null) {
            synchronized (ShortsPrefs.class) {
                local = sInstance;
                if (local == null) {
                    local = new ShortsPrefs(context);
                    sInstance = local;
                }
            }
        }
        return local;
    }

    public void addListener(@NonNull Listener listener) {
        for (WeakReference<Listener> ref : mListeners) {
            if (ref.get() == listener) {
                return;
            }
        }
        mListeners.add(new WeakReference<>(listener));
    }

    public void removeListener(@NonNull Listener listener) {
        for (WeakReference<Listener> ref : mListeners) {
            Listener existing = ref.get();
            if (existing == null || existing == listener) {
                mListeners.remove(ref);
            }
        }
    }

    private void notifyChanged() {
        syncMediaServiceDataSafe();
        Iterator<WeakReference<Listener>> it = mListeners.iterator();
        while (it.hasNext()) {
            Listener listener = it.next().get();
            if (listener == null) {
                mListeners.removeIf(ref -> ref.get() == null);
            } else {
                listener.onShortsPrefsChanged();
            }
        }
    }

    // -------------------------------------------------------------------------
    // Master & Surface Visibility
    // -------------------------------------------------------------------------

    public boolean isShortsEnabled() {
        return mPrefs.getBoolean(KEY_SHORTS_ENABLED, true);
    }

    public void setShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SHORTS_ENABLED, enabled).apply();
        notifyChanged();
    }

    public boolean isShortsTabEnabled() {
        return mPrefs.getBoolean(KEY_SHORTS_TAB, true);
    }

    public void setShortsTabEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SHORTS_TAB, enabled).apply();
        notifyChanged();
    }

    public boolean effectiveShortsTabEnabled() {
        return isShortsEnabled() && isShortsTabEnabled();
    }

    public boolean isHomeShortsEnabled() {
        return mPrefs.getBoolean(KEY_HOME_SHELVES, true);
    }

    public void setHomeShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_HOME_SHELVES, enabled).apply();
        notifyChanged();
    }

    public boolean effectiveHomeShortsEnabled() {
        return isShortsEnabled() && isHomeShortsEnabled();
    }

    public boolean isHistoryShortsEnabled() {
        return mPrefs.getBoolean(KEY_HISTORY_SHORTS, true);
    }

    public void setHistoryShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_HISTORY_SHORTS, enabled).apply();
        notifyChanged();
    }

    public boolean effectiveHistoryShortsEnabled() {
        return isShortsEnabled() && isHistoryShortsEnabled();
    }

    public boolean isSearchShortsEnabled() {
        return mPrefs.getBoolean(KEY_SEARCH_SHORTS, true);
    }

    public void setSearchShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SEARCH_SHORTS, enabled).apply();
        notifyChanged();
    }

    public boolean isSearchChipWhenHiddenEnabled() {
        return mPrefs.getBoolean(KEY_SEARCH_CHIP_WHEN_HIDDEN, false);
    }

    public void setSearchChipWhenHiddenEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SEARCH_CHIP_WHEN_HIDDEN, enabled).apply();
        notifyChanged();
    }

    /** Whether Shorts shelves / items appear in mixed "All" search results. */
    public boolean effectiveSearchMixedShortsEnabled() {
        return isShortsEnabled() && isSearchShortsEnabled();
    }

    /** Whether the dedicated "Shorts" filter chip is available in Search. */
    public boolean effectiveSearchShortsChipEnabled() {
        return isShortsEnabled() ? isSearchShortsEnabled() : isSearchChipWhenHiddenEnabled();
    }

    public boolean isSubscriptionsShortsEnabled() {
        return mPrefs.getBoolean(KEY_SUBSCRIPTIONS_SHORTS, true);
    }

    public void setSubscriptionsShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SUBSCRIPTIONS_SHORTS, enabled).apply();
        notifyChanged();
    }

    public boolean effectiveSubscriptionsShortsEnabled() {
        return isShortsEnabled() && isSubscriptionsShortsEnabled();
    }

    public boolean isChannelShortsEnabled() {
        return mPrefs.getBoolean(KEY_CHANNEL_SHORTS, true);
    }

    public void setChannelShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_CHANNEL_SHORTS, enabled).apply();
        notifyChanged();
    }

    public boolean effectiveChannelShortsEnabled() {
        return isShortsEnabled() && isChannelShortsEnabled();
    }

    // -------------------------------------------------------------------------
    // Player Behavior
    // -------------------------------------------------------------------------

    public boolean isVerticalPlayerEnabled() {
        return mPrefs.getBoolean(KEY_VERTICAL_PLAYER, true);
    }

    public void setVerticalPlayerEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_VERTICAL_PLAYER, enabled).apply();
        notifyChanged();
    }

    /** When false, tapping a Short opens NewTube's standard full video player instead. */
    public boolean effectiveVerticalPlayerEnabled() {
        return isShortsEnabled() && isVerticalPlayerEnabled();
    }

    public int getPlaybackMode() {
        int mode = mPrefs.getInt(KEY_PLAYBACK_MODE, MODE_LOOP);
        return (mode >= MODE_LOOP && mode <= MODE_AUTO_INTERVAL) ? mode : MODE_LOOP;
    }

    public void setPlaybackMode(int mode) {
        int clamped = (mode >= MODE_LOOP && mode <= MODE_AUTO_INTERVAL) ? mode : MODE_LOOP;
        mPrefs.edit().putInt(KEY_PLAYBACK_MODE, clamped).apply();
        notifyChanged();
    }

    public int getAutoScrollSeconds() {
        int sec = mPrefs.getInt(KEY_AUTO_SCROLL_SEC, DEFAULT_AUTO_SCROLL_SEC);
        return Math.max(MIN_AUTO_SCROLL_SEC, Math.min(MAX_AUTO_SCROLL_SEC, sec));
    }

    public void setAutoScrollSeconds(int seconds) {
        int clamped = Math.max(MIN_AUTO_SCROLL_SEC, Math.min(MAX_AUTO_SCROLL_SEC, seconds));
        mPrefs.edit().putInt(KEY_AUTO_SCROLL_SEC, clamped).apply();
        notifyChanged();
    }

    public float getPlaybackSpeed() {
        float speed = mPrefs.getFloat(KEY_PLAYBACK_SPEED, 1.0f);
        return (speed >= 0.25f && speed <= 2.5f) ? speed : 1.0f;
    }

    public void setPlaybackSpeed(float speed) {
        float clamped = Math.max(0.25f, Math.min(2.5f, speed));
        mPrefs.edit().putFloat(KEY_PLAYBACK_SPEED, clamped).apply();
        notifyChanged();
    }

    /** {@link #QUALITY_AUTO}, or the wanted short side in pixels (1080, 720, ...). */
    public int getQuality() {
        return mPrefs.getInt(KEY_QUALITY, QUALITY_AUTO);
    }

    public void setQuality(int quality) {
        mPrefs.edit().putInt(KEY_QUALITY, Math.max(QUALITY_AUTO, quality)).apply();
        notifyChanged();
    }

    public boolean isContinueIntoFeedEnabled() {
        return mPrefs.getBoolean(KEY_CONTINUE_INTO_FEED, true);
    }

    public void setContinueIntoFeedEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_CONTINUE_INTO_FEED, enabled).apply();
        notifyChanged();
    }

    public boolean effectiveContinueIntoFeedEnabled() {
        return isShortsEnabled() && isContinueIntoFeedEnabled();
    }

    public int getUiMode() {
        int mode = mPrefs.getInt(KEY_UI_MODE, UI_DEFAULT);
        return (mode >= UI_DEFAULT && mode <= UI_IMMERSIVE) ? mode : UI_DEFAULT;
    }

    public void setUiMode(int mode) {
        int clamped = (mode >= UI_DEFAULT && mode <= UI_IMMERSIVE) ? mode : UI_DEFAULT;
        mPrefs.edit().putInt(KEY_UI_MODE, clamped).apply();
        notifyChanged();
    }

    public boolean isBackgroundPlayEnabled() {
        return mPrefs.getBoolean(KEY_BACKGROUND_PLAY, false);
    }

    public void setBackgroundPlayEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_BACKGROUND_PLAY, enabled).apply();
        notifyChanged();
    }

    public boolean isHideWatchedShortsEnabled() {
        return mPrefs.getBoolean(KEY_HIDE_WATCHED, false);
    }

    public void setHideWatchedShortsEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_HIDE_WATCHED, enabled).apply();
        notifyChanged();
    }

    // -------------------------------------------------------------------------
    // MediaServiceData Synchronization
    // -------------------------------------------------------------------------

    /**
     * Keeps MediaServiceCore's {@code CONTENT_SHORTS_*} bitmask aligned with the user's Shorts
     * settings. MediaServiceData defaults to hiding History & Subscriptions Shorts; clearing those
     * bits when enabled ensures YouTube's InnerTube responses actually return Shorts.
     */
    public static void syncMediaServiceData(@NonNull Context context) {
        instance(context).syncMediaServiceDataSafe();
    }

    private void syncMediaServiceDataSafe() {
        try {
            MediaServiceData data = MediaServiceData.instance();
            if (data == null) {
                return;
            }
            data.setContentHidden(MediaServiceData.CONTENT_SHORTS_HOME, !effectiveHomeShortsEnabled());
            data.setContentHidden(MediaServiceData.CONTENT_SHORTS_HISTORY, !effectiveHistoryShortsEnabled());
            data.setContentHidden(MediaServiceData.CONTENT_SHORTS_SEARCH, !effectiveSearchShortsChipEnabled());
            data.setContentHidden(MediaServiceData.CONTENT_SHORTS_SUBSCRIPTIONS, !effectiveSubscriptionsShortsEnabled());
            data.setContentHidden(MediaServiceData.CONTENT_SHORTS_CHANNEL, !effectiveChannelShortsEnabled());
            data.setContentHidden(MediaServiceData.CONTENT_SHORTS_TRENDING, !isShortsEnabled());
        } catch (Throwable ignored) {
            // In isolated Robolectric tests MediaServiceData may not have GlobalPreferences initialized.
        }
    }
}
