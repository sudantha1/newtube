package com.newtube.mobile.ui.shorts;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.common.MobileActivity;

import java.util.Collections;
import java.util.List;

/**
 * Full-screen vertical Shorts player Activity, launched whenever the user taps a Short from
 * a Home shelf, History shelf/grid, Search results, or Channel page.
 *
 * <p>Respects {@link ShortsPrefs#effectiveVerticalPlayerEnabled()}: if the user disabled the
 * vertical Shorts player in Settings, {@link #open} routes to NewTube's standard video player
 * instead (mirroring Flow's {@code openShortsOrPlayer}).</p>
 */
public class MobileShortsActivity extends MobileActivity implements ShortsFeedController.Host {
    private static final String EXTRA_HANDOFF_TOKEN = "shorts_handoff_token";

    private ShortsFeedController mController;

    /**
     * Opens {@code tapped} in the vertical Shorts player (preserving {@code shelf} for backward
     * and forward swiping), or falls back to the regular video player if vertical Shorts playback
     * is disabled in Settings.
     */
    public static void open(@NonNull Context context, @Nullable List<Video> shelf,
                            @NonNull Video tapped, @Nullable String sourceLabel,
                            boolean continueIntoFeed) {
        if (!ShortsPrefs.instance(context).effectiveVerticalPlayerEnabled()) {
            PlaybackPresenter.instance(context).openVideo(tapped);
            return;
        }
        List<Video> queue = (shelf != null && !shelf.isEmpty())
                ? shelf : Collections.singletonList(tapped);
        int token = ShortsQueueHandoff.put(queue, tapped, sourceLabel, continueIntoFeed);
        Intent intent = new Intent(context, MobileShortsActivity.class);
        intent.putExtra(EXTRA_HANDOFF_TOKEN, token);
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.view_shorts_feed);

        registerBackHandler(this::finish);

        View root = findViewById(R.id.shorts_feed_root);
        mController = new ShortsFeedController(this, root);
        applyIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntent(intent);
    }

    private void applyIntent(@Nullable Intent intent) {
        int token = intent != null ? intent.getIntExtra(EXTRA_HANDOFF_TOKEN, -1) : -1;
        ShortsQueueHandoff.Snapshot snapshot = token > 0 ? ShortsQueueHandoff.get(token) : null;
        if (snapshot != null) {
            mController.setInitialQueue(snapshot.videos, snapshot.startIndex,
                    snapshot.sourceLabel, snapshot.continueIntoFeed);
        } else {
            mController.setInitialQueue(Collections.emptyList(), 0, null, true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mController != null) {
            mController.onShow();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mController != null) {
            mController.onHide(!isFinishing());
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mController != null) {
            mController.destroy();
            mController = null;
        }
    }

    @NonNull
    @Override
    public Activity getActivity() {
        return this;
    }

    @Override
    public boolean showBackButton() {
        return true;
    }

    @Override
    public void onBackRequested() {
        finish();
    }
}
