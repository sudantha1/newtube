package com.newtube.mobile.ui.shorts;

import android.animation.ObjectAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.MediaItemService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;
import com.liskovsoft.smartyoutubetv2.common.misc.MediaServiceManager;
import com.liskovsoft.smartyoutubetv2.common.misc.VideoDownloads;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.newtube.mobile.ui.common.MobileSnackbar;
import com.newtube.mobile.ui.search.MobileSearchActivity;
import com.newtube.mobile.ui.settings.MobileSettingsActivity;
import com.newtube.mobile.ui.settings.SettingsPages;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;

/**
 * Reusable vertical Shorts player &amp; infinite feed controller, modeled on Flow's
 * {@code ShortsScreen}:
 * <ul>
 *   <li>Powers BOTH the embedded <b>Shorts tab</b> inside {@code MobileBrowseActivity} (with
 *       bottom nav visible) AND standalone full-screen {@link MobileShortsActivity} (launched
 *       from Home shelves, History, Search, or Channels).</li>
 *   <li>3-slot {@link ShortsPlayerPool} with {@link PagerSnapHelper}, instant poster-to-first-frame
 *       handoff, tap play/pause, double-tap like burst, press-and-hold 2x speed boost.</li>
 *   <li>Right action rail (Like, Dislike, Comments sheet, Share, More options, spinning channel
 *       disc), bottom-left channel subscribe + metadata, interactive red seekbar.</li>
 *   <li>Loop, Auto-next, and Auto-interval modes (with countdown pill &amp; sheet-open deferral),
 *       Default / Minimal / Immersive UI modes, and automatic watch history recording via
 *       {@link ShortsWatchTracker}.</li>
 * </ul>
 */
public final class ShortsFeedController implements ShortsPlayerPool.SlotCallback, ShortsPrefs.Listener {
    private static final long PROGRESS_TICK_MS = 500L;
    private static final long HISTORY_TICK_MS = 5_000L;
    private static final long IMMERSIVE_HIDE_MS = 2_600L;
    private static final int PAGINATION_THRESHOLD = 3;
    private static final int METADATA_AHEAD = 3;
    private static final long BUFFERING_SPINNER_DELAY_MS = 700L;

    public interface Host {
        @NonNull Activity getActivity();
        boolean showBackButton();
        void onBackRequested();
    }

    private static final class ReelMetaState {
        @Nullable String title;
        @Nullable String author;
        @Nullable String channelId;
        @Nullable String avatarUrl;
        @Nullable String description;
        @Nullable String viewCount;
        @Nullable String likeCount;
        @Nullable String commentsCount;
        @Nullable String commentsKey;
        int likeStatus = MediaItemMetadata.LIKE_STATUS_INDIFFERENT;
        boolean subscribed;
        boolean loaded;
    }

    private final Host mHost;
    private final Context mContext;
    private final View mRoot;
    private final RecyclerView mPager;
    private final LinearLayoutManager mLayoutManager;
    private final PagerSnapHelper mSnapHelper = new PagerSnapHelper();
    private final View mLoadingState;
    private final View mEmptyState;
    private final TextView mEmptyMessage;
    private final View mPagingProgress;
    private final View mTopBack;
    private final View mTopBadge;
    private final TextView mTopTitle;
    private final ShortsPlayerPool mPlayerPool;
    private final ShortsPrefs mPrefs;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private final List<Video> mVideos = new ArrayList<>();
    private final Set<String> mSeenIds = new HashSet<>();
    private final Map<String, ReelMetaState> mMetaByVideoId = Collections.synchronizedMap(new HashMap<>());
    private final ReelAdapter mAdapter = new ReelAdapter();

    @Nullable private MediaGroup mLastFeedGroup;
    @Nullable private Disposable mFeedDisposable;
    private final CompositeDisposable mMetaDisposables = new CompositeDisposable();
    private final Set<String> mMetaPending = new HashSet<>();
    @Nullable private Disposable mActionDisposable;

    private int mCurrentPosition = -1;
    private boolean mVisible;
    private boolean mSheetOpen;
    private boolean mDeferredAutoAdvance;
    private boolean mContinueIntoFeed = true;
    private boolean mLoadingFeed;
    private boolean mFeedLoadedOnce;
    private boolean mScrubbing;
    private boolean mImmersiveChromeVisible;
    private long mLastHistorySaveMs;
    private long mActiveStartedAtMs;
    private long mActiveAccumulatedMs;

    private final Runnable mProgressTicker = new Runnable() {
        @Override
        public void run() {
            if (!mVisible || mCurrentPosition < 0 || mCurrentPosition >= mVideos.size()) {
                return;
            }
            updateActiveProgressTick();
            if (mPlayerPool.isActivePlaying()) {
                mHandler.postDelayed(this, PROGRESS_TICK_MS);
            }
        }
    };

    private final Runnable mHideImmersiveChrome = this::hideImmersiveChromeIfNeeded;

    private void hideImmersiveChromeIfNeeded() {
        if (mPrefs.getUiMode() == ShortsPrefs.UI_IMMERSIVE) {
            mImmersiveChromeVisible = false;
            ReelHolder holder = findHolder(mCurrentPosition);
            if (holder != null) {
                holder.applyUiMode(mPrefs.getUiMode(), false);
            }
        }
    }

    public ShortsFeedController(@NonNull Host host, @NonNull View root) {
        mHost = host;
        mContext = host.getActivity();
        mRoot = root;
        mPrefs = ShortsPrefs.instance(mContext);
        mPlayerPool = new ShortsPlayerPool(mContext);
        mPlayerPool.setCallback(this);
        mPlayerPool.setPlaybackMode(mPrefs.getPlaybackMode());
        mPlayerPool.setBaseSpeed(mPrefs.getPlaybackSpeed());
        mPlayerPool.setQuality(mPrefs.getQuality());

        mPager = root.findViewById(R.id.shorts_pager);
        mLoadingState = root.findViewById(R.id.shorts_loading_state);
        mEmptyState = root.findViewById(R.id.shorts_empty_state);
        mEmptyMessage = root.findViewById(R.id.shorts_empty_message);
        mPagingProgress = root.findViewById(R.id.shorts_paging_progress);
        mTopBack = root.findViewById(R.id.shorts_top_back);
        mTopBadge = root.findViewById(R.id.shorts_top_badge);
        mTopTitle = root.findViewById(R.id.shorts_top_title);

        if (mHost.showBackButton()) {
            mTopBack.setVisibility(View.VISIBLE);
            mTopBadge.setVisibility(View.GONE);
            mTopBack.setOnClickListener(v -> mHost.onBackRequested());
        } else {
            mTopBack.setVisibility(View.GONE);
            mTopBadge.setVisibility(View.VISIBLE);
        }

        root.findViewById(R.id.shorts_top_search).setOnClickListener(v -> {
            Intent intent = MobileSearchActivity.intentForShorts(mContext);
            mContext.startActivity(intent);
        });
        root.findViewById(R.id.shorts_top_settings).setOnClickListener(v ->
                mContext.startActivity(MobileSettingsActivity.intent(mContext, SettingsPages.SHORTS)));
        root.findViewById(R.id.shorts_empty_retry).setOnClickListener(v -> loadInitialFeed(true));

        mLayoutManager = new LinearLayoutManager(mContext, RecyclerView.VERTICAL, false) {
            @Override
            protected void calculateExtraLayoutSpace(@NonNull RecyclerView.State state, @NonNull int[] extra) {
                // Keep the next page laid out, so its poster and first frame are ready before the swipe.
                extra[0] = 0;
                extra[1] = mPager.getHeight();
            }
        };
        mPager.setLayoutManager(mLayoutManager);
        mPager.setAdapter(mAdapter);
        mPager.setItemAnimator(null);
        mSnapHelper.attachToRecyclerView(mPager);

        mPager.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                // Start the incoming Short once it is the nearer page, not after the fling settles.
                if (dy != 0 && mVisible) {
                    int snapped = findSnappedPosition();
                    if (snapped != RecyclerView.NO_POSITION && snapped != mCurrentPosition) {
                        activatePage(snapped);
                    }
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    int snapped = findSnappedPosition();
                    if (snapped != RecyclerView.NO_POSITION && snapped != mCurrentPosition) {
                        activatePage(snapped);
                    }
                }
            }
        });

        mPrefs.addListener(this);
    }

    /** Configures an initial shelf/queue snapshot (used by {@link MobileShortsActivity}). */
    public void setInitialQueue(@NonNull List<Video> videos, int startIndex,
                                @Nullable String sourceLabel, boolean continueIntoFeed) {
        mContinueIntoFeed = continueIntoFeed;
        if (!TextUtils.isEmpty(sourceLabel)) {
            mTopTitle.setText(sourceLabel);
        } else {
            mTopTitle.setText(R.string.mobile_shorts_title);
        }

        mVideos.clear();
        mSeenIds.clear();
        for (Video v : videos) {
            if (v != null && !TextUtils.isEmpty(v.videoId) && mSeenIds.add(v.videoId)) {
                mVideos.add(v);
            }
        }
        mAdapter.notifyDataSetChanged();
        mFeedLoadedOnce = !mVideos.isEmpty();

        if (!mVideos.isEmpty()) {
            int clamped = Math.max(0, Math.min(startIndex, mVideos.size() - 1));
            mLoadingState.setVisibility(View.GONE);
            mEmptyState.setVisibility(View.GONE);
            mPager.scrollToPosition(clamped);
            mCurrentPosition = -1;
            mPager.post(() -> {
                if (mVisible) {
                    activatePage(clamped);
                } else {
                    mCurrentPosition = clamped;
                }
            });
            if (mContinueIntoFeed && mVideos.size() - clamped <= PAGINATION_THRESHOLD) {
                loadMoreShorts();
            }
        } else {
            loadInitialFeed(false);
        }
    }

    /** Called when the Shorts surface becomes visible (tab selected or Activity resumed). */
    public void onShow() {
        mVisible = true;
        mPlayerPool.setPlaybackMode(mPrefs.getPlaybackMode());
        mPlayerPool.setBaseSpeed(mPrefs.getPlaybackSpeed());
        mPlayerPool.setQuality(mPrefs.getQuality());

        if (mVideos.isEmpty()) {
            loadInitialFeed(false);
        } else {
            int target = mCurrentPosition >= 0 && mCurrentPosition < mVideos.size()
                    ? mCurrentPosition : 0;
            mPager.post(() -> {
                if (!mVisible) {
                    return;
                }
                if (mCurrentPosition != target || mPlayerPool.getActivePlayer() == null) {
                    activatePage(target);
                } else {
                    mPlayerPool.resumeActive();
                    mActiveStartedAtMs = SystemClock.elapsedRealtime();
                    startProgressTicker();
                    updateActiveDiscSpin(true);
                }
            });
        }
    }

    /** Called when leaving the Shorts tab or pausing the Activity. */
    public void onHide(boolean allowBackgroundAudio) {
        mVisible = false;
        stopProgressTicker();
        mHandler.removeCallbacks(mHideImmersiveChrome);
        saveCurrentHistory(false);
        saveSnapshot();
        updateActiveDiscSpin(false);
        if (!allowBackgroundAudio || !mPrefs.isBackgroundPlayEnabled()) {
            mPlayerPool.pauseAll();
        }
    }

    /** Reloads the Shorts feed (e.g. when re-tapping the Shorts tab). */
    public void refresh() {
        saveCurrentHistory(false);
        mPlayerPool.clearAll();
        mMetaDisposables.clear();
        mMetaPending.clear();
        mMetaByVideoId.clear();
        ShortsStartup.clearMetadata();
        mCurrentPosition = -1;
        mVideos.clear();
        mSeenIds.clear();
        mLastFeedGroup = null;
        mAdapter.notifyDataSetChanged();
        loadInitialFeed(true);
    }

    public void destroy() {
        mVisible = false;
        stopProgressTicker();
        mHandler.removeCallbacksAndMessages(null);
        mPrefs.removeListener(this);
        saveCurrentHistory(false);
        RxHelper.disposeActions(mFeedDisposable, mActionDisposable);
        mMetaDisposables.clear();
        mPlayerPool.release();
    }

    @Override
    public void onShortsPrefsChanged() {
        mHandler.post(() -> {
            mPlayerPool.setPlaybackMode(mPrefs.getPlaybackMode());
            mPlayerPool.setBaseSpeed(mPrefs.getPlaybackSpeed());
            mPlayerPool.setQuality(mPrefs.getQuality());
            ReelHolder holder = findHolder(mCurrentPosition);
            if (holder != null) {
                holder.applyUiMode(mPrefs.getUiMode(), mImmersiveChromeVisible);
                holder.updateAutoScrollBadge(0, false);
            }
        });
    }

    // -------------------------------------------------------------------------
    // Feed Loading & Infinite Pagination
    // -------------------------------------------------------------------------

    private void loadInitialFeed(boolean force) {
        if (mLoadingFeed && !force) {
            return;
        }
        RxHelper.disposeActions(mFeedDisposable);
        mLoadingFeed = true;
        // Open straight into a video: last visit's unseen Shorts play while fresh ones load.
        if (!force && mVideos.isEmpty()) {
            showSnapshot();
        }
        if (mVideos.isEmpty()) {
            mLoadingState.setVisibility(View.VISIBLE);
            mEmptyState.setVisibility(View.GONE);
        }

        mFeedDisposable = RxHelper.execute(ShortsStartup.feed(),
                group -> {
                    mLoadingFeed = false;
                    mFeedLoadedOnce = true;
                    mLoadingState.setVisibility(View.GONE);
                    mPagingProgress.setVisibility(View.GONE);
                    if (group != null) {
                        mLastFeedGroup = group;
                        appendMediaGroup(group);
                    }
                    if (mVideos.isEmpty()) {
                        showEmpty(R.string.mobile_shorts_empty);
                    } else if (mVisible && mCurrentPosition < 0) {
                        mPager.post(() -> {
                            if (mVisible && mCurrentPosition < 0 && !mVideos.isEmpty()) {
                                activatePage(0);
                            }
                        });
                    }
                },
                error -> {
                    mLoadingFeed = false;
                    mLoadingState.setVisibility(View.GONE);
                    mPagingProgress.setVisibility(View.GONE);
                    if (mVideos.isEmpty()) {
                        showEmpty(R.string.mobile_shorts_error);
                    }
                });
    }

    private void showSnapshot() {
        for (Video video : ShortsStartup.snapshot(mContext)) {
            if (!(mPrefs.isHideWatchedShortsEnabled() && ShortsWatchTracker.isWatched(mContext, video))
                    && mSeenIds.add(video.videoId)) {
                mVideos.add(video);
            }
        }
        if (mVideos.isEmpty()) {
            return;
        }
        mAdapter.notifyDataSetChanged();
        mLoadingState.setVisibility(View.GONE);
        mEmptyState.setVisibility(View.GONE);
        mPager.post(() -> {
            if (mVisible && mCurrentPosition < 0 && !mVideos.isEmpty()) {
                activatePage(0);
            }
        });
    }

    /** Remembers the Shorts not reached yet, for the next time the app opens. */
    private void saveSnapshot() {
        // Only the Shorts tab: a shelf or search queue is not the feed.
        if (!mHost.showBackButton() && mCurrentPosition >= 0 && mCurrentPosition + 1 < mVideos.size()) {
            ShortsStartup.saveSnapshot(mContext, mVideos.subList(mCurrentPosition + 1, mVideos.size()));
        }
    }

    private void loadMoreShorts() {
        if (mLoadingFeed || !mContinueIntoFeed || !mPrefs.effectiveContinueIntoFeedEnabled()) {
            return;
        }
        mLoadingFeed = true;
        mPagingProgress.setVisibility(View.VISIBLE);

        ContentService contentService = YouTubeServiceManager.instance().getContentService();
        io.reactivex.rxjava3.core.Observable<MediaGroup> source =
                (mLastFeedGroup != null && !TextUtils.isEmpty(mLastFeedGroup.getNextPageKey()))
                        ? contentService.continueGroupObserve(mLastFeedGroup)
                        : contentService.getShortsObserve();

        RxHelper.disposeActions(mFeedDisposable);
        mFeedDisposable = RxHelper.execute(source,
                group -> {
                    mLoadingFeed = false;
                    mPagingProgress.setVisibility(View.GONE);
                    if (group != null) {
                        mLastFeedGroup = group;
                        appendMediaGroup(group);
                    }
                },
                error -> {
                    mLoadingFeed = false;
                    mPagingProgress.setVisibility(View.GONE);
                });
    }

    private void appendMediaGroup(@NonNull MediaGroup group) {
        List<MediaItem> items = group.getMediaItems();
        if (items == null || items.isEmpty()) {
            return;
        }
        boolean hideWatched = mPrefs.isHideWatchedShortsEnabled();
        int start = mVideos.size();
        for (MediaItem item : items) {
            if (item == null || TextUtils.isEmpty(item.getVideoId())) {
                continue;
            }
            Video video = Video.from(item);
            video.isShorts = true;
            if (hideWatched && ShortsWatchTracker.isWatched(mContext, video)) {
                continue;
            }
            if (mSeenIds.add(video.videoId)) {
                mVideos.add(video);
            }
        }
        if (mVideos.size() > start) {
            mEmptyState.setVisibility(View.GONE);
            mAdapter.notifyItemRangeInserted(start, mVideos.size() - start);
            // If we just appended below the current Short, warm up the next neighbor immediately.
            if (mVisible && mCurrentPosition >= 0 && mCurrentPosition + 1 == start) {
                mPlayerPool.preload(mCurrentPosition, mVideos);
            }
        }
    }

    private void showEmpty(int msgRes) {
        mEmptyMessage.setText(msgRes);
        mEmptyState.setVisibility(View.VISIBLE);
    }

    // -------------------------------------------------------------------------
    // Page Activation & Metadata Enrichment
    // -------------------------------------------------------------------------

    private void activatePage(int position) {
        if (position < 0 || position >= mVideos.size()) {
            return;
        }
        // Record history & stop disc on the outgoing Short before switching.
        if (mCurrentPosition >= 0 && mCurrentPosition != position) {
            saveCurrentHistory(false);
            updateActiveDiscSpin(false);
        }

        mCurrentPosition = position;
        mDeferredAutoAdvance = false;
        mActiveAccumulatedMs = 0L;
        mActiveStartedAtMs = SystemClock.elapsedRealtime();
        mLastHistorySaveMs = 0L;

        Video video = mVideos.get(position);
        mPlayerPool.activate(position, mVideos, mVisible);

        ReelHolder holder = findHolder(position);
        if (holder != null) {
            mPlayerPool.attachView(position, video.videoId, holder.mPlayerView);
            holder.setPosterVisible(!mPlayerPool.hasRenderedFirstFrame(position, video.videoId));
            holder.setErrorVisible(false, null);
            holder.applyUiMode(mPrefs.getUiMode(), false);
            holder.bindMetaState(video, mMetaByVideoId.get(video.videoId));
        }

        loadMetadataAround(position);
        startProgressTicker();

        if (mVideos.size() - 1 - position <= PAGINATION_THRESHOLD) {
            loadMoreShorts();
        }
    }

    /** Counts and channel for this Short and the next few, so they are there before the swipe. */
    private void loadMetadataAround(int position) {
        for (int i = position; i <= position + METADATA_AHEAD && i < mVideos.size(); i++) {
            loadMetadataForReel(mVideos.get(i));
        }
    }

    private void loadMetadataForReel(@NonNull Video video) {
        if (TextUtils.isEmpty(video.videoId)) {
            return;
        }
        ReelMetaState existing = mMetaByVideoId.get(video.videoId);
        if ((existing != null && existing.loaded) || !mMetaPending.add(video.videoId)) {
            return;
        }
        mMetaDisposables.add(RxHelper.execute(ShortsStartup.metadata(video.videoId),
                metadata -> {
                    mMetaPending.remove(video.videoId);
                    if (metadata != null) {
                        applyMetadata(video, metadata);
                    }
                },
                error -> {
                    // Best-effort metadata; reel still plays with title/channel from formatInfo.
                    mMetaPending.remove(video.videoId);
                }));
    }

    private void applyMetadata(@NonNull Video video, @NonNull MediaItemMetadata metadata) {
        ReelMetaState state = getOrCreateMeta(video.videoId);
        state.title = !TextUtils.isEmpty(metadata.getTitle()) ? metadata.getTitle() : state.title;
        state.author = !TextUtils.isEmpty(metadata.getAuthor()) ? metadata.getAuthor() : state.author;
        state.channelId = !TextUtils.isEmpty(metadata.getChannelId()) ? metadata.getChannelId() : state.channelId;
        state.avatarUrl = !TextUtils.isEmpty(metadata.getAuthorImageUrl()) ? metadata.getAuthorImageUrl() : state.avatarUrl;
        state.description = metadata.getDescription();
        state.viewCount = metadata.getViewCount();
        state.likeCount = metadata.getLikeCount();
        state.commentsCount = metadata.getCommentsCount();
        state.commentsKey = metadata.getCommentsKey();
        state.likeStatus = metadata.getLikeStatus();
        state.subscribed = metadata.isSubscribed();
        state.loaded = true;

        // Enrich the Video model so watch history & channel navigation have full info.
        if (!TextUtils.isEmpty(state.title) && TextUtils.isEmpty(video.title)) {
            video.title = state.title;
        }
        if (!TextUtils.isEmpty(state.author)) {
            video.author = state.author;
        }
        if (!TextUtils.isEmpty(state.channelId)) {
            video.channelId = state.channelId;
        }

        // The page may be the one on screen or a neighbour already laid out.
        for (int i = 0; i < mPager.getChildCount(); i++) {
            RecyclerView.ViewHolder holder = mPager.getChildViewHolder(mPager.getChildAt(i));
            if (holder instanceof ReelHolder && ((ReelHolder) holder).isBoundTo(video.videoId)) {
                ((ReelHolder) holder).bindMetaState(video, state);
            }
        }
    }

    @NonNull
    private ReelMetaState getOrCreateMeta(@NonNull String videoId) {
        ReelMetaState state = mMetaByVideoId.get(videoId);
        if (state == null) {
            state = new ReelMetaState();
            mMetaByVideoId.put(videoId, state);
        }
        return state;
    }

    private int findSnappedPosition() {
        View snapView = mSnapHelper.findSnapView(mLayoutManager);
        return snapView != null ? mLayoutManager.getPosition(snapView) : RecyclerView.NO_POSITION;
    }

    @Nullable
    private ReelHolder findHolder(int position) {
        if (position < 0) {
            return null;
        }
        RecyclerView.ViewHolder vh = mPager.findViewHolderForAdapterPosition(position);
        return vh instanceof ReelHolder ? (ReelHolder) vh : null;
    }

    // -------------------------------------------------------------------------
    // ShortsPlayerPool.SlotCallback
    // -------------------------------------------------------------------------

    @Override
    public void onFirstFrameRendered(int index, @NonNull String videoId) {
        ReelHolder holder = findHolder(index);
        if (holder != null && holder.isBoundTo(videoId)) {
            holder.setPosterVisible(false);
            holder.setBuffering(false);
            holder.setErrorVisible(false, null);
        }
    }

    @Override
    public void onBufferingChanged(int index, @NonNull String videoId, boolean buffering) {
        if (index != mCurrentPosition) {
            return;
        }
        ReelHolder holder = findHolder(index);
        if (holder != null && holder.isBoundTo(videoId)) {
            holder.setBuffering(buffering);
        }
    }

    @Override
    public void onPlayingChanged(int index, @NonNull String videoId, boolean playing) {
        if (index != mCurrentPosition) {
            return;
        }
        if (playing) {
            mActiveStartedAtMs = SystemClock.elapsedRealtime();
            startProgressTicker();
        } else {
            if (mActiveStartedAtMs > 0) {
                mActiveAccumulatedMs += SystemClock.elapsedRealtime() - mActiveStartedAtMs;
                mActiveStartedAtMs = 0L;
            }
            stopProgressTicker();
        }
        updateActiveDiscSpin(playing && mVisible);
    }

    @Override
    public void onShortEnded(int index, @NonNull String videoId) {
        if (index != mCurrentPosition) {
            return;
        }
        saveCurrentHistory(true);
        int mode = mPrefs.getPlaybackMode();
        if (mode == ShortsPrefs.MODE_AUTO_NEXT || mode == ShortsPrefs.MODE_AUTO_INTERVAL) {
            advanceToNextShort();
        }
    }

    @Override
    public void onShortLooped(int index, @NonNull String videoId) {
        if (index != mCurrentPosition) {
            return;
        }
        // Mark monotonic completion when a looping Short wraps around.
        saveCurrentHistory(true);
    }

    @Override
    public void onShortError(int index, @NonNull String videoId, @Nullable String message) {
        if (index != mCurrentPosition) {
            return;
        }
        ReelHolder holder = findHolder(index);
        if (holder != null && holder.isBoundTo(videoId)) {
            holder.setBuffering(false);
            holder.setErrorVisible(true, message);
        }
    }

    @Override
    public void onFormatResolved(int index, @NonNull String videoId, @NonNull MediaItemFormatInfo formatInfo) {
        if (index < 0 || index >= mVideos.size()) {
            return;
        }
        Video video = mVideos.get(index);
        if (!videoId.equals(video.videoId)) {
            return;
        }
        ReelMetaState state = getOrCreateMeta(videoId);
        if (TextUtils.isEmpty(state.title) && !TextUtils.isEmpty(formatInfo.getTitle())) {
            state.title = formatInfo.getTitle();
            if (TextUtils.isEmpty(video.title)) {
                video.title = state.title;
            }
        }
        if (TextUtils.isEmpty(state.author) && !TextUtils.isEmpty(formatInfo.getAuthor())) {
            state.author = formatInfo.getAuthor();
            if (TextUtils.isEmpty(video.author)) {
                video.author = state.author;
            }
        }
        if (TextUtils.isEmpty(state.channelId) && !TextUtils.isEmpty(formatInfo.getChannelId())) {
            state.channelId = formatInfo.getChannelId();
            if (TextUtils.isEmpty(video.channelId)) {
                video.channelId = state.channelId;
            }
        }
        if (TextUtils.isEmpty(state.description) && !TextUtils.isEmpty(formatInfo.getDescription())) {
            state.description = formatInfo.getDescription();
        }
        if (index == mCurrentPosition) {
            ReelHolder holder = findHolder(index);
            if (holder != null && holder.isBoundTo(videoId)) {
                holder.bindMetaState(video, state);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Progress Tick, Watch History & Auto-Scroll
    // -------------------------------------------------------------------------

    private void startProgressTicker() {
        mHandler.removeCallbacks(mProgressTicker);
        if (mVisible) {
            mHandler.postDelayed(mProgressTicker, PROGRESS_TICK_MS);
        }
    }

    private void stopProgressTicker() {
        mHandler.removeCallbacks(mProgressTicker);
    }

    private void updateActiveProgressTick() {
        long posMs = mPlayerPool.getActivePositionMs();
        long durMs = mPlayerPool.getActiveDurationMs();
        ReelHolder holder = findHolder(mCurrentPosition);
        if (holder != null && !mScrubbing && durMs > 0) {
            int progress = (int) Math.min(1000L, (posMs * 1000L) / durMs);
            holder.mSeekBar.setProgress(progress);
        }

        // Incremental watch history recording (1.5s first touch, then every 5s).
        long now = SystemClock.elapsedRealtime();
        if (posMs >= ShortsWatchTracker.MIN_TOUCH_MS
                && (mLastHistorySaveMs == 0L || now - mLastHistorySaveMs >= HISTORY_TICK_MS)) {
            mLastHistorySaveMs = now;
            saveCurrentHistory(false);
        }

        // Auto-interval mode countdown & advance (Flow-style).
        if (mPrefs.getPlaybackMode() == ShortsPrefs.MODE_AUTO_INTERVAL && mPlayerPool.isActivePlaying()) {
            long elapsedMs = mActiveAccumulatedMs
                    + (mActiveStartedAtMs > 0 ? (now - mActiveStartedAtMs) : 0L);
            int targetSec = mPrefs.getAutoScrollSeconds();
            int remainingSec = Math.max(0, (int) Math.ceil((targetSec * 1000L - elapsedMs) / 1000.0));
            if (holder != null) {
                holder.updateAutoScrollBadge(remainingSec, remainingSec > 0);
            }
            if (elapsedMs >= targetSec * 1000L) {
                saveCurrentHistory(false);
                advanceToNextShort();
            }
        } else if (holder != null) {
            holder.updateAutoScrollBadge(0, false);
        }
    }

    private void saveCurrentHistory(boolean completed) {
        if (mCurrentPosition < 0 || mCurrentPosition >= mVideos.size()) {
            return;
        }
        Video current = mVideos.get(mCurrentPosition);
        long posMs = mPlayerPool.getActivePositionMs();
        long durMs = mPlayerPool.getActiveDurationMs();
        ShortsWatchTracker.recordProgress(mContext, current, posMs, durMs, completed);
    }

    private void advanceToNextShort() {
        if (mSheetOpen) {
            mDeferredAutoAdvance = true;
            return;
        }
        int next = mCurrentPosition + 1;
        if (next < mVideos.size()) {
            mPager.smoothScrollToPosition(next);
        }
    }

    private void updateActiveDiscSpin(boolean spinning) {
        ReelHolder holder = findHolder(mCurrentPosition);
        if (holder != null) {
            holder.setDiscSpinning(spinning);
        }
    }

    // -------------------------------------------------------------------------
    // User Actions (Like, Dislike, Subscribe, Comments, Share, More Sheet)
    // -------------------------------------------------------------------------

    private void onLikeClicked(@NonNull Video video, @NonNull ReelHolder holder, boolean onlyLike) {
        if (!isSignedIn()) {
            MobileSnackbar.show(mContext, R.string.mobile_shorts_sign_in_required);
            return;
        }
        ReelMetaState state = getOrCreateMeta(video.videoId);
        boolean wasLiked = state.likeStatus == MediaItemMetadata.LIKE_STATUS_LIKE;
        if (onlyLike && wasLiked) {
            return;
        }
        int newStatus = wasLiked
                ? MediaItemMetadata.LIKE_STATUS_INDIFFERENT
                : MediaItemMetadata.LIKE_STATUS_LIKE;
        state.likeStatus = newStatus;
        holder.bindMetaState(video, state);

        MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();
        MediaItem mediaItem = video.toMediaItem();
        RxHelper.disposeActions(mActionDisposable);
        mActionDisposable = RxHelper.execute(
                wasLiked ? service.removeLikeObserve(mediaItem) : service.setLikeObserve(mediaItem),
                ignored -> { },
                error -> { });
    }

    private void onDislikeClicked(@NonNull Video video, @NonNull ReelHolder holder) {
        if (!isSignedIn()) {
            MobileSnackbar.show(mContext, R.string.mobile_shorts_sign_in_required);
            return;
        }
        ReelMetaState state = getOrCreateMeta(video.videoId);
        boolean wasDisliked = state.likeStatus == MediaItemMetadata.LIKE_STATUS_DISLIKE;
        state.likeStatus = wasDisliked
                ? MediaItemMetadata.LIKE_STATUS_INDIFFERENT
                : MediaItemMetadata.LIKE_STATUS_DISLIKE;
        holder.bindMetaState(video, state);

        MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();
        MediaItem mediaItem = video.toMediaItem();
        RxHelper.disposeActions(mActionDisposable);
        mActionDisposable = RxHelper.execute(
                wasDisliked ? service.removeDislikeObserve(mediaItem) : service.setDislikeObserve(mediaItem),
                ignored -> { },
                error -> { });
    }

    private void onSubscribeClicked(@NonNull Video video, @NonNull ReelHolder holder) {
        if (!isSignedIn()) {
            MobileSnackbar.show(mContext, R.string.mobile_shorts_sign_in_required);
            return;
        }
        ReelMetaState state = getOrCreateMeta(video.videoId);
        String channelId = !TextUtils.isEmpty(state.channelId) ? state.channelId : video.channelId;
        if (TextUtils.isEmpty(channelId)) {
            return;
        }
        boolean target = !state.subscribed;
        state.subscribed = target;
        holder.bindMetaState(video, state);

        MediaItemService service = YouTubeServiceManager.instance().getMediaItemService();
        RxHelper.disposeActions(mActionDisposable);
        mActionDisposable = RxHelper.execute(
                target ? service.subscribeObserve(channelId) : service.unsubscribeObserve(channelId),
                ignored -> { },
                error -> { });
    }

    private void onCommentsClicked(@NonNull Video video) {
        ReelMetaState state = mMetaByVideoId.get(video.videoId);
        String key = state != null ? state.commentsKey : null;
        String count = state != null ? state.commentsCount : null;
        mSheetOpen = true;
        ShortsCommentsSheet.show(mContext, video.videoId, key, count, () -> {
            mSheetOpen = false;
            if (mDeferredAutoAdvance) {
                mDeferredAutoAdvance = false;
                advanceToNextShort();
            }
        });
    }

    private void onShareClicked(@NonNull Video video) {
        String url = "https://youtube.com/shorts/" + video.videoId;
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_SUBJECT, video.getTitle() != null ? video.getTitle() : "");
        share.putExtra(Intent.EXTRA_TEXT, url);
        mContext.startActivity(Intent.createChooser(share, mContext.getString(R.string.mobile_shorts_share)));
    }

    private void onOpenChannel(@NonNull Video video) {
        ReelMetaState state = mMetaByVideoId.get(video.videoId);
        String channelId = state != null && !TextUtils.isEmpty(state.channelId)
                ? state.channelId : video.channelId;
        if (TextUtils.isEmpty(channelId)) {
            return;
        }
        Video channel = Video.from(video);
        channel.channelId = channelId;
        if (state != null && !TextUtils.isEmpty(state.author)) {
            channel.author = state.author;
        }
        MediaServiceManager.chooseChannelPresenter(mContext, channel);
    }

    private void onShowDescription(@NonNull Video video) {
        ReelMetaState state = mMetaByVideoId.get(video.videoId);
        String title = state != null && !TextUtils.isEmpty(state.title)
                ? state.title : (video.getTitle() != null ? video.getTitle() : mContext.getString(R.string.mobile_shorts_description));
        String desc = state != null && !TextUtils.isEmpty(state.description)
                ? state.description : mContext.getString(R.string.mobile_shorts_no_description);
        mSheetOpen = true;
        new MaterialAlertDialogBuilder(mContext, R.style.MobileAlertDialog)
                .setTitle(title)
                .setMessage(desc)
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener(d -> onDialogClosed())
                .show();
    }

    private void onMoreClicked(@NonNull Video video) {
        mSheetOpen = true;
        String modeLabel = playbackModeLabel(mPrefs.getPlaybackMode());
        String speedLabel = String.format(Locale.US, "%.2gx", mPrefs.getPlaybackSpeed());
        String uiLabel = uiModeLabel(mPrefs.getUiMode());

        String[] items = new String[] {
                mContext.getString(R.string.mobile_settings_shorts_playback_mode) + ": " + modeLabel,
                mContext.getString(R.string.mobile_settings_shorts_speed) + ": " + speedLabel,
                mContext.getString(R.string.mobile_settings_shorts_ui_mode) + ": " + uiLabel,
                mContext.getString(R.string.mobile_shorts_description),
                mContext.getString(R.string.mobile_shorts_open_channel),
                mContext.getString(R.string.mobile_shorts_open_regular_player),
                mContext.getString(R.string.mobile_shorts_copy_link),
                mContext.getString(R.string.mobile_settings_shorts),
                mContext.getString(R.string.mobile_shorts_quality) + ": " + qualityLabel(mPrefs.getQuality())
        };

        new MaterialAlertDialogBuilder(mContext, R.style.MobileAlertDialog)
                .setTitle(R.string.mobile_shorts_title)
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            showPlaybackModePicker();
                            break;
                        case 1:
                            showSpeedPicker();
                            break;
                        case 2:
                            showUiModePicker();
                            break;
                        case 3:
                            onShowDescription(video);
                            break;
                        case 4:
                            onOpenChannel(video);
                            break;
                        case 5:
                            mPlayerPool.pauseAll();
                            PlaybackPresenter.instance(mContext).openVideo(video);
                            break;
                        case 6:
                            ClipboardManager cm = (ClipboardManager) mContext.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("Short URL",
                                        "https://youtube.com/shorts/" + video.videoId));
                                Toast.makeText(mContext, R.string.mobile_shorts_link_copied, Toast.LENGTH_SHORT).show();
                            }
                            break;
                        case 7:
                            mContext.startActivity(MobileSettingsActivity.intent(mContext, SettingsPages.SHORTS));
                            break;
                        case 8:
                            showQualityPicker();
                            break;
                        default:
                            break;
                    }
                })
                .setOnDismissListener(d -> onDialogClosed())
                .show();
    }

    private void showPlaybackModePicker() {
        String[] labels = new String[] {
                mContext.getString(R.string.mobile_settings_shorts_mode_loop),
                mContext.getString(R.string.mobile_settings_shorts_mode_auto_next),
                mContext.getString(R.string.mobile_settings_shorts_mode_auto_interval)
                        + " (" + mPrefs.getAutoScrollSeconds() + "s)"
        };
        mSheetOpen = true;
        new MaterialAlertDialogBuilder(mContext, R.style.MobileAlertDialog)
                .setTitle(R.string.mobile_settings_shorts_playback_mode)
                .setSingleChoiceItems(labels, mPrefs.getPlaybackMode(), (dialog, which) -> {
                    mPrefs.setPlaybackMode(which);
                    dialog.dismiss();
                })
                .setOnDismissListener(d -> onDialogClosed())
                .show();
    }

    private String qualityLabel(int quality) {
        return quality == ShortsPrefs.QUALITY_AUTO
                ? mContext.getString(R.string.mobile_shorts_quality_auto) : quality + "p";
    }

    private void showQualityPicker() {
        final int[] values = new int[] {ShortsPrefs.QUALITY_AUTO, 1080, 720, 480, 360, 240};
        String[] labels = new String[values.length];
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            labels[i] = qualityLabel(values[i]);
            if (values[i] == mPrefs.getQuality()) {
                selected = i;
            }
        }
        mSheetOpen = true;
        new MaterialAlertDialogBuilder(mContext, R.style.MobileAlertDialog)
                .setTitle(R.string.mobile_shorts_quality)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    mPrefs.setQuality(values[which]);
                    dialog.dismiss();
                })
                .setOnDismissListener(d -> onDialogClosed())
                .show();
    }

    private void showSpeedPicker() {
        final float[] speeds = new float[] {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
        String[] labels = new String[speeds.length];
        int currentIdx = 2;
        float current = mPrefs.getPlaybackSpeed();
        for (int i = 0; i < speeds.length; i++) {
            labels[i] = String.format(Locale.US, "%.2gx", speeds[i]);
            if (Math.abs(speeds[i] - current) < 0.05f) {
                currentIdx = i;
            }
        }
        mSheetOpen = true;
        new MaterialAlertDialogBuilder(mContext, R.style.MobileAlertDialog)
                .setTitle(R.string.mobile_settings_shorts_speed)
                .setSingleChoiceItems(labels, currentIdx, (dialog, which) -> {
                    mPrefs.setPlaybackSpeed(speeds[which]);
                    dialog.dismiss();
                })
                .setOnDismissListener(d -> onDialogClosed())
                .show();
    }

    private void showUiModePicker() {
        String[] labels = new String[] {
                mContext.getString(R.string.mobile_settings_shorts_ui_default),
                mContext.getString(R.string.mobile_settings_shorts_ui_minimal),
                mContext.getString(R.string.mobile_settings_shorts_ui_immersive)
        };
        mSheetOpen = true;
        new MaterialAlertDialogBuilder(mContext, R.style.MobileAlertDialog)
                .setTitle(R.string.mobile_settings_shorts_ui_mode)
                .setSingleChoiceItems(labels, mPrefs.getUiMode(), (dialog, which) -> {
                    mPrefs.setUiMode(which);
                    dialog.dismiss();
                })
                .setOnDismissListener(d -> onDialogClosed())
                .show();
    }

    private void onDialogClosed() {
        mSheetOpen = false;
        if (mDeferredAutoAdvance) {
            mDeferredAutoAdvance = false;
            advanceToNextShort();
        }
    }

    private String playbackModeLabel(int mode) {
        switch (mode) {
            case ShortsPrefs.MODE_AUTO_NEXT:
                return mContext.getString(R.string.mobile_settings_shorts_mode_auto_next);
            case ShortsPrefs.MODE_AUTO_INTERVAL:
                return mContext.getString(R.string.mobile_settings_shorts_mode_auto_interval);
            case ShortsPrefs.MODE_LOOP:
            default:
                return mContext.getString(R.string.mobile_settings_shorts_mode_loop);
        }
    }

    private String uiModeLabel(int mode) {
        switch (mode) {
            case ShortsPrefs.UI_MINIMAL:
                return mContext.getString(R.string.mobile_settings_shorts_ui_minimal);
            case ShortsPrefs.UI_IMMERSIVE:
                return mContext.getString(R.string.mobile_settings_shorts_ui_immersive);
            case ShortsPrefs.UI_DEFAULT:
            default:
                return mContext.getString(R.string.mobile_settings_shorts_ui_default);
        }
    }

    private static boolean isSignedIn() {
        try {
            return MediaServiceManager.instance().getSelectedAccount() != null;
        } catch (Throwable e) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // RecyclerView Adapter & Reel ViewHolder
    // -------------------------------------------------------------------------

    private final class ReelAdapter extends RecyclerView.Adapter<ReelHolder> {
        @Override
        public int getItemCount() {
            return mVideos.size();
        }

        @NonNull
        @Override
        public ReelHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_shorts_reel, parent, false);
            return new ReelHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ReelHolder holder, int position) {
            holder.bind(position, mVideos.get(position));
        }

        @Override
        public void onViewRecycled(@NonNull ReelHolder holder) {
            super.onViewRecycled(holder);
            holder.unbind();
        }
    }

    private final class ReelHolder extends RecyclerView.ViewHolder {
        final PlayerView mPlayerView;
        final ImageView mPoster;
        final View mBuffering;
        final View mCenterBadge;
        final ImageView mCenterBadgeIcon;
        final ImageView mLikeBurst;
        final View mSpeedPill;
        final TextView mAutoScrollBadge;
        final View mErrorOverlay;
        final TextView mErrorText;
        final View mChrome;
        final ImageButton mBtnLike;
        final TextView mLabelLike;
        final ImageButton mBtnDislike;
        final TextView mLabelDislike;
        final ImageButton mBtnComments;
        final TextView mLabelComments;
        final ImageButton mBtnShare;
        final TextView mLabelShare;
        final ImageButton mBtnMore;
        final View mDiscContainer;
        final ImageView mDiscAvatar;
        final ImageView mChannelAvatar;
        final TextView mChannelName;
        final TextView mBtnSubscribe;
        final TextView mTitle;
        final TextView mMeta;
        final SeekBar mSeekBar;

        @Nullable private Video mBoundVideo;
        private int mBoundPosition = -1;
        @Nullable private ObjectAnimator mDiscAnimator;
        private final Runnable mShowBuffering;

        @SuppressLint("ClickableViewAccessibility")
        ReelHolder(@NonNull View itemView) {
            super(itemView);
            mPlayerView = itemView.findViewById(R.id.shorts_player_view);
            mPoster = itemView.findViewById(R.id.shorts_poster);
            mBuffering = itemView.findViewById(R.id.shorts_buffering);
            mShowBuffering = () -> mBuffering.setVisibility(View.VISIBLE);
            mCenterBadge = itemView.findViewById(R.id.shorts_center_badge);
            mCenterBadgeIcon = itemView.findViewById(R.id.shorts_center_badge_icon);
            mLikeBurst = itemView.findViewById(R.id.shorts_like_burst);
            mSpeedPill = itemView.findViewById(R.id.shorts_speed_pill);
            mAutoScrollBadge = itemView.findViewById(R.id.shorts_autoscroll_badge);
            mErrorOverlay = itemView.findViewById(R.id.shorts_error_overlay);
            mErrorText = itemView.findViewById(R.id.shorts_error_text);
            mChrome = itemView.findViewById(R.id.shorts_chrome);
            mBtnLike = itemView.findViewById(R.id.shorts_btn_like);
            mLabelLike = itemView.findViewById(R.id.shorts_label_like);
            mBtnDislike = itemView.findViewById(R.id.shorts_btn_dislike);
            mLabelDislike = itemView.findViewById(R.id.shorts_label_dislike);
            mBtnComments = itemView.findViewById(R.id.shorts_btn_comments);
            mLabelComments = itemView.findViewById(R.id.shorts_label_comments);
            mBtnShare = itemView.findViewById(R.id.shorts_btn_share);
            mLabelShare = itemView.findViewById(R.id.shorts_label_share);
            mBtnMore = itemView.findViewById(R.id.shorts_btn_more);
            mDiscContainer = itemView.findViewById(R.id.shorts_disc_container);
            mDiscAvatar = itemView.findViewById(R.id.shorts_disc_avatar);
            mChannelAvatar = itemView.findViewById(R.id.shorts_channel_avatar);
            mChannelName = itemView.findViewById(R.id.shorts_channel_name);
            mBtnSubscribe = itemView.findViewById(R.id.shorts_btn_subscribe);
            mTitle = itemView.findViewById(R.id.shorts_title);
            mMeta = itemView.findViewById(R.id.shorts_meta);
            mSeekBar = itemView.findViewById(R.id.shorts_seekbar);

            itemView.findViewById(R.id.shorts_retry_btn).setOnClickListener(v -> {
                if (mBoundVideo != null && mBoundPosition >= 0) {
                    setErrorVisible(false, null);
                    setBuffering(true);
                    mPlayerPool.retry(mBoundPosition, mBoundVideo);
                }
            });

            mBtnLike.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    onLikeClicked(mBoundVideo, this, false);
                }
            });
            mBtnDislike.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    onDislikeClicked(mBoundVideo, this);
                }
            });
            mBtnComments.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    onCommentsClicked(mBoundVideo);
                }
            });
            itemView.findViewById(R.id.shorts_btn_download).setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    VideoDownloads.request(mContext, mBoundVideo);
                }
            });
            mBtnShare.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    onShareClicked(mBoundVideo);
                }
            });
            mBtnMore.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    onMoreClicked(mBoundVideo);
                }
            });
            mBtnSubscribe.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    onSubscribeClicked(mBoundVideo, this);
                }
            });
            View.OnClickListener openChannel = v -> {
                if (mBoundVideo != null) {
                    onOpenChannel(mBoundVideo);
                }
            };
            mChannelAvatar.setOnClickListener(openChannel);
            mChannelName.setOnClickListener(openChannel);
            mDiscContainer.setOnClickListener(openChannel);
            mTitle.setOnClickListener(v -> {
                if (mBoundVideo != null) {
                    onShowDescription(mBoundVideo);
                }
            });

            mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (fromUser) {
                        long dur = mPlayerPool.getActiveDurationMs();
                        if (dur > 0) {
                            mPlayerPool.seekActiveTo((dur * progress) / 1000L);
                        }
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                    mScrubbing = true;
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    mScrubbing = false;
                }
            });

            GestureDetector gestureDetector = new GestureDetector(mContext,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                            if (mPrefs.getUiMode() == ShortsPrefs.UI_IMMERSIVE && !mImmersiveChromeVisible) {
                                mImmersiveChromeVisible = true;
                                applyUiMode(ShortsPrefs.UI_IMMERSIVE, true);
                                mHandler.removeCallbacks(mHideImmersiveChrome);
                                mHandler.postDelayed(mHideImmersiveChrome, IMMERSIVE_HIDE_MS);
                                return true;
                            }
                            boolean nowPlaying = mPlayerPool.togglePlayPause();
                            itemView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                            animateCenterPlayPause(nowPlaying);
                            return true;
                        }

                        @Override
                        public boolean onDoubleTap(@NonNull MotionEvent e) {
                            if (mBoundVideo != null) {
                                itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                                animateLikeBurst();
                                onLikeClicked(mBoundVideo, ReelHolder.this, true);
                            }
                            return true;
                        }

                        @Override
                        public void onLongPress(@NonNull MotionEvent e) {
                            itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                            mPlayerPool.beginSpeedBoost(2.0f);
                            mSpeedPill.setVisibility(View.VISIBLE);
                        }
                    });

            mPlayerView.setOnTouchListener((v, event) -> {
                gestureDetector.onTouchEvent(event);
                int action = event.getActionMasked();
                if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                        && mPlayerPool.isSpeedBoosted()) {
                    mPlayerPool.endSpeedBoost();
                    mSpeedPill.setVisibility(View.GONE);
                }
                return true;
            });
        }

        boolean isBoundTo(@NonNull String videoId) {
            return mBoundVideo != null && videoId.equals(mBoundVideo.videoId);
        }

        void bind(int position, @NonNull Video video) {
            mBoundPosition = position;
            mBoundVideo = video;
            mSeekBar.setProgress(0);
            mSpeedPill.setVisibility(View.GONE);
            mAutoScrollBadge.setVisibility(View.GONE);
            setErrorVisible(false, null);
            setBuffering(false);
            setDiscSpinning(false);

            String primary = ShortsThumbnails.posterUrl(video);
            String fallback = ShortsThumbnails.fallbackUrl(video);
            Glide.with(mPoster)
                    .load(!TextUtils.isEmpty(primary) ? primary : fallback)
                    .error(!TextUtils.isEmpty(fallback)
                            ? Glide.with(mPoster).load(fallback).format(DecodeFormat.PREFER_RGB_565)
                            : null)
                    .format(DecodeFormat.PREFER_RGB_565)
                    .centerCrop()
                    .into(mPoster);

            boolean rendered = mPlayerPool.hasRenderedFirstFrame(position, video.videoId);
            setPosterVisible(!rendered);
            mPlayerPool.attachView(position, video.videoId, mPlayerView);

            bindMetaState(video, mMetaByVideoId.get(video.videoId));
            applyUiMode(mPrefs.getUiMode(), mImmersiveChromeVisible);
        }

        void bindMetaState(@NonNull Video video, @Nullable ReelMetaState state) {
            String title = state != null && !TextUtils.isEmpty(state.title)
                    ? state.title : (video.getTitle() != null ? video.getTitle() : "");
            mTitle.setText(title);

            String author = state != null && !TextUtils.isEmpty(state.author)
                    ? state.author : (video.getAuthor() != null ? video.getAuthor() : "");
            mChannelName.setText(!TextUtils.isEmpty(author) ? author : mContext.getString(R.string.mobile_shorts_title));

            String meta = state != null && !TextUtils.isEmpty(state.viewCount)
                    ? state.viewCount : ShortsThumbnails.shortMeta(video);
            if (!TextUtils.isEmpty(meta)) {
                mMeta.setText(meta);
                mMeta.setVisibility(View.VISIBLE);
            } else {
                mMeta.setVisibility(View.GONE);
            }

            if (state != null && !TextUtils.isEmpty(state.avatarUrl)) {
                Glide.with(mChannelAvatar).load(state.avatarUrl).circleCrop()
                        .placeholder(R.drawable.ic_watch_channel_placeholder).into(mChannelAvatar);
                Glide.with(mDiscAvatar).load(state.avatarUrl).circleCrop()
                        .placeholder(R.drawable.ic_watch_channel_placeholder).into(mDiscAvatar);
            } else {
                mChannelAvatar.setImageResource(R.drawable.ic_watch_channel_placeholder);
                mDiscAvatar.setImageResource(R.drawable.ic_watch_channel_placeholder);
            }

            boolean liked = state != null && state.likeStatus == MediaItemMetadata.LIKE_STATUS_LIKE;
            boolean disliked = state != null && state.likeStatus == MediaItemMetadata.LIKE_STATUS_DISLIKE;
            mBtnLike.setImageResource(liked ? R.drawable.ic_watch_thumb_up : R.drawable.ic_watch_thumb_up_outline);
            mBtnDislike.setImageResource(disliked ? R.drawable.ic_watch_thumb_down : R.drawable.ic_watch_thumb_down_outline);

            mLabelLike.setText(state != null && !TextUtils.isEmpty(state.likeCount)
                    ? state.likeCount : mContext.getString(R.string.mobile_shorts_like));
            mLabelComments.setText(state != null && !TextUtils.isEmpty(state.commentsCount)
                    ? state.commentsCount : mContext.getString(R.string.mobile_shorts_comments));

            boolean subscribed = state != null && state.subscribed;
            mBtnSubscribe.setText(subscribed ? R.string.mobile_shorts_subscribed : R.string.mobile_shorts_subscribe);
            mBtnSubscribe.setBackgroundResource(subscribed
                    ? R.drawable.bg_shorts_subscribed_pill : R.drawable.bg_shorts_subscribe_pill);
            mBtnSubscribe.setTextColor(subscribed ? 0xFFFFFFFF : 0xFF000000);
        }

        void applyUiMode(int uiMode, boolean immersiveRevealed) {
            boolean showLabels = uiMode != ShortsPrefs.UI_MINIMAL;
            int labelVis = showLabels ? View.VISIBLE : View.GONE;
            mLabelLike.setVisibility(labelVis);
            mLabelDislike.setVisibility(labelVis);
            mLabelComments.setVisibility(labelVis);
            mLabelShare.setVisibility(labelVis);
            itemView.findViewById(R.id.shorts_label_download).setVisibility(labelVis);

            if (uiMode == ShortsPrefs.UI_IMMERSIVE) {
                float targetAlpha = immersiveRevealed ? 1f : 0f;
                mChrome.animate().cancel();
                mChrome.animate().alpha(targetAlpha).setDuration(180).start();
            } else {
                mChrome.animate().cancel();
                mChrome.setAlpha(1f);
            }
        }

        void setPosterVisible(boolean visible) {
            if (visible) {
                mPoster.animate().cancel();
                mPoster.setAlpha(1f);
                mPoster.setVisibility(View.VISIBLE);
            } else if (mPoster.getVisibility() == View.VISIBLE) {
                mPoster.animate().alpha(0f).setDuration(120)
                        .withEndAction(() -> mPoster.setVisibility(View.GONE))
                        .start();
            }
        }

        void setBuffering(boolean buffering) {
            // Short stalls pass unnoticed; only a real wait shows the spinner.
            mHandler.removeCallbacks(mShowBuffering);
            if (buffering) {
                mHandler.postDelayed(mShowBuffering, BUFFERING_SPINNER_DELAY_MS);
            } else {
                mBuffering.setVisibility(View.GONE);
            }
        }

        void setErrorVisible(boolean visible, @Nullable String reason) {
            mErrorOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible) {
                mErrorText.setText(!TextUtils.isEmpty(reason)
                        ? reason : mContext.getString(R.string.mobile_shorts_playback_error));
            }
        }

        void updateAutoScrollBadge(int remainingSec, boolean visible) {
            if (visible && remainingSec > 0) {
                mAutoScrollBadge.setText(mContext.getString(R.string.mobile_shorts_auto_scroll_badge, remainingSec));
                mAutoScrollBadge.setVisibility(View.VISIBLE);
            } else {
                mAutoScrollBadge.setVisibility(View.GONE);
            }
        }

        void setDiscSpinning(boolean spinning) {
            if (spinning) {
                if (mDiscAnimator == null) {
                    mDiscAnimator = ObjectAnimator.ofFloat(mDiscContainer, View.ROTATION, 0f, 360f);
                    mDiscAnimator.setDuration(4_500L);
                    mDiscAnimator.setRepeatCount(ObjectAnimator.INFINITE);
                    mDiscAnimator.setInterpolator(new LinearInterpolator());
                }
                if (!mDiscAnimator.isStarted()) {
                    mDiscAnimator.start();
                } else if (mDiscAnimator.isPaused()) {
                    mDiscAnimator.resume();
                }
            } else if (mDiscAnimator != null && mDiscAnimator.isRunning()) {
                mDiscAnimator.pause();
            }
        }

        private void animateCenterPlayPause(boolean playing) {
            mCenterBadgeIcon.setImageResource(playing ? R.drawable.ic_player_play : R.drawable.ic_player_pause);
            mCenterBadge.animate().cancel();
            mCenterBadge.setVisibility(View.VISIBLE);
            mCenterBadge.setScaleX(0.75f);
            mCenterBadge.setScaleY(0.75f);
            mCenterBadge.setAlpha(0.95f);
            mCenterBadge.animate()
                    .scaleX(1.08f)
                    .scaleY(1.08f)
                    .alpha(0f)
                    .setDuration(550L)
                    .withEndAction(() -> mCenterBadge.setVisibility(View.GONE))
                    .start();
        }

        private void animateLikeBurst() {
            mLikeBurst.animate().cancel();
            mLikeBurst.setVisibility(View.VISIBLE);
            mLikeBurst.setScaleX(0.5f);
            mLikeBurst.setScaleY(0.5f);
            mLikeBurst.setAlpha(1f);
            mLikeBurst.animate()
                    .scaleX(1.25f)
                    .scaleY(1.25f)
                    .alpha(0f)
                    .setDuration(750L)
                    .withEndAction(() -> mLikeBurst.setVisibility(View.GONE))
                    .start();
        }

        void unbind() {
            setBuffering(false);
            setDiscSpinning(false);
            if (mDiscAnimator != null) {
                mDiscAnimator.cancel();
                mDiscAnimator = null;
            }
            mPlayerPool.detachView(mPlayerView);
            Glide.with(mPoster).clear(mPoster);
            mBoundVideo = null;
            mBoundPosition = -1;
        }
    }
}
