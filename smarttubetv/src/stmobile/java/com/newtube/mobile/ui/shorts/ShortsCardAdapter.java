package com.newtube.mobile.ui.shorts;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Adapter rendering 9:16 portrait Short cards either in a horizontal shelf ({@code gridMode=false})
 * or a responsive multi-column vertical grid ({@code gridMode=true}, e.g. History Shorts / Search
 * Shorts).
 */
public final class ShortsCardAdapter extends RecyclerView.Adapter<ShortsCardAdapter.ShortCardHolder> {
    public interface Listener {
        void onShortClicked(@NonNull List<Video> shelf, @NonNull Video video);

        default boolean onShortLongClicked(@NonNull Video video) {
            return false;
        }
    }

    private final List<Video> mItems = new ArrayList<>();
    private final boolean mGridMode;
    private final Listener mListener;
    private boolean mUseRemoveAction;

    public ShortsCardAdapter(boolean gridMode, @NonNull Listener listener) {
        mGridMode = gridMode;
        mListener = listener;
    }

    /** Optional: switches the top-right overflow icon to a close icon for one-tap History removal. */
    public void setUseRemoveAction(boolean useRemoveAction) {
        mUseRemoveAction = useRemoveAction;
    }

    public void submitList(@Nullable List<Video> items) {
        mItems.clear();
        if (items != null) {
            mItems.addAll(items);
        }
        notifyDataSetChanged();
    }

    @NonNull
    public List<Video> getItems() {
        return new ArrayList<>(mItems);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ShortCardHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        int layoutRes = mGridMode ? R.layout.item_shorts_grid_card : R.layout.item_shorts_card;
        View view = LayoutInflater.from(parent.getContext()).inflate(layoutRes, parent, false);
        return new ShortCardHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ShortCardHolder holder, int position) {
        holder.bind(mItems.get(position));
    }

    @Override
    public void onViewRecycled(@NonNull ShortCardHolder holder) {
        super.onViewRecycled(holder);
        holder.unbind();
    }

    final class ShortCardHolder extends RecyclerView.ViewHolder {
        private final View mCardRoot;
        private final ImageView mThumb;
        private final View mWatchedBadge;
        private final ImageButton mOverflow;
        private final TextView mTitle;
        private final TextView mMeta;
        private final ProgressBar mProgress;
        @Nullable private Video mVideo;

        ShortCardHolder(@NonNull View itemView) {
            super(itemView);
            mCardRoot = itemView.findViewById(R.id.short_card_root);
            mThumb = itemView.findViewById(R.id.short_card_thumb);
            mWatchedBadge = itemView.findViewById(R.id.short_card_watched);
            mOverflow = itemView.findViewById(R.id.short_card_overflow);
            mTitle = itemView.findViewById(R.id.short_card_title);
            mMeta = itemView.findViewById(R.id.short_card_meta);
            mProgress = itemView.findViewById(R.id.short_card_progress);

            mCardRoot.setOnClickListener(v -> {
                if (mVideo != null) {
                    mListener.onShortClicked(new ArrayList<>(mItems), mVideo);
                }
            });
            mCardRoot.setOnLongClickListener(v -> mVideo != null && mListener.onShortLongClicked(mVideo));
            mOverflow.setOnClickListener(v -> {
                if (mVideo != null) {
                    mListener.onShortLongClicked(mVideo);
                }
            });
        }

        void bind(@NonNull Video video) {
            mVideo = video;
            Context ctx = itemView.getContext();

            String title = video.getTitle();
            mTitle.setText(title != null ? title : "");

            String meta = ShortsThumbnails.shortMeta(video);
            if (!TextUtils.isEmpty(meta)) {
                mMeta.setText(meta);
                mMeta.setVisibility(View.VISIBLE);
            } else {
                mMeta.setVisibility(View.GONE);
            }

            if (mUseRemoveAction) {
                mOverflow.setImageResource(R.drawable.ic_sheet_close);
                mOverflow.setContentDescription(ctx.getString(R.string.mobile_shorts_remove_history));
            } else {
                mOverflow.setImageResource(R.drawable.ic_mobile_more_vert);
                mOverflow.setContentDescription(ctx.getString(R.string.mobile_player_more));
            }

            float watchedPct = ShortsWatchTracker.getPercentWatched(ctx, video);
            boolean watched = watchedPct >= ShortsWatchTracker.COMPLETE_FRACTION * 100f;
            mWatchedBadge.setVisibility(watched ? View.VISIBLE : View.GONE);
            if (watchedPct > 1f) {
                mProgress.setProgress(Math.min(100, Math.round(watchedPct)));
                mProgress.setVisibility(View.VISIBLE);
            } else {
                mProgress.setVisibility(View.GONE);
            }

            String primary = ShortsThumbnails.posterUrl(video);
            String fallback = ShortsThumbnails.fallbackUrl(video);
            if (!TextUtils.isEmpty(primary)) {
                Glide.with(mThumb)
                        .load(primary)
                        .error(!TextUtils.isEmpty(fallback)
                                ? Glide.with(mThumb).load(fallback).format(DecodeFormat.PREFER_RGB_565)
                                : null)
                        .format(DecodeFormat.PREFER_RGB_565)
                        .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                        .centerCrop()
                        .into(mThumb);
            } else if (!TextUtils.isEmpty(fallback)) {
                Glide.with(mThumb)
                        .load(fallback)
                        .format(DecodeFormat.PREFER_RGB_565)
                        .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                        .centerCrop()
                        .into(mThumb);
            } else {
                mThumb.setImageDrawable(null);
            }
        }

        void unbind() {
            mVideo = null;
            Glide.with(mThumb).clear(mThumb);
        }
    }
}
