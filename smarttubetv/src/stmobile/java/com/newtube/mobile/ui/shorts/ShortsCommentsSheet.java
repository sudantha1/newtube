package com.newtube.mobile.ui.shorts;

import android.content.Context;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.liskovsoft.mediaserviceinterfaces.CommentsService;
import com.liskovsoft.mediaserviceinterfaces.data.CommentGroup;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;

import java.util.ArrayList;
import java.util.List;

import io.reactivex.rxjava3.disposables.Disposable;

/**
 * Clean Material bottom sheet displaying comments for a Short using {@link CommentsService},
 * with automatic infinite-scroll pagination and full Light / Dark / Pure Black theme support.
 */
final class ShortsCommentsSheet {
    private ShortsCommentsSheet() {
    }

    static void show(@NonNull Context context, @NonNull String videoId, @Nullable String commentsKey,
                     @Nullable String commentsCount, @Nullable Runnable onDismiss) {
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        View root = LayoutInflater.from(context).inflate(R.layout.sheet_shorts_comments, null, false);
        dialog.setContentView(root);

        TextView titleView = root.findViewById(R.id.shorts_comments_title);
        if (!TextUtils.isEmpty(commentsCount)) {
            titleView.setText(context.getString(R.string.mobile_shorts_comments) + " · " + commentsCount);
        }
        root.findViewById(R.id.shorts_comments_close).setOnClickListener(v -> dialog.dismiss());

        RecyclerView list = root.findViewById(R.id.shorts_comments_list);
        View loading = root.findViewById(R.id.shorts_comments_loading);
        TextView empty = root.findViewById(R.id.shorts_comments_empty);

        CommentAdapter adapter = new CommentAdapter();
        LinearLayoutManager lm = new LinearLayoutManager(context);
        list.setLayoutManager(lm);
        list.setAdapter(adapter);

        final Disposable[] activeRequest = new Disposable[1];
        final String[] nextKey = {commentsKey};
        final boolean[] isLoading = {false};
        final boolean[] metadataAsked = {false};
        final int[] emptyPages = {0};

        Runnable loadNext = new Runnable() {
            @Override
            public void run() {
                if (isLoading[0]) {
                    return;
                }
                if (adapter.getItemCount() == 0) {
                    loading.setVisibility(View.VISIBLE);
                    empty.setVisibility(View.GONE);
                }
                // Opened before the reel's metadata arrived: ask for the comments key first.
                if (TextUtils.isEmpty(nextKey[0]) && !metadataAsked[0] && adapter.getItemCount() == 0) {
                    metadataAsked[0] = true;
                    isLoading[0] = true;
                    final Runnable self = this;
                    activeRequest[0] = RxHelper.execute(
                            YouTubeServiceManager.instance().getMediaItemService().getMetadataObserve(videoId),
                            metadata -> {
                                isLoading[0] = false;
                                nextKey[0] = metadata != null ? metadata.getCommentsKey() : null;
                                self.run();
                            },
                            error -> {
                                isLoading[0] = false;
                                metadataAsked[0] = false;
                                loading.setVisibility(View.GONE);
                                empty.setText(R.string.mobile_shorts_comments_error);
                                empty.setVisibility(View.VISIBLE);
                            });
                    return;
                }
                if (TextUtils.isEmpty(nextKey[0])) {
                    if (adapter.getItemCount() == 0) {
                        loading.setVisibility(View.GONE);
                        empty.setText(R.string.mobile_shorts_no_comments);
                        empty.setVisibility(View.VISIBLE);
                    }
                    return;
                }
                isLoading[0] = true;
                String keyToLoad = nextKey[0];
                nextKey[0] = null;
                final Runnable self = this;
                CommentsService service = YouTubeServiceManager.instance().getCommentsService();
                activeRequest[0] = RxHelper.execute(service.getCommentsObserve(keyToLoad),
                        (CommentGroup group) -> {
                            isLoading[0] = false;
                            int before = adapter.getItemCount();
                            if (group != null) {
                                if (group.getComments() != null) {
                                    adapter.append(group.getComments());
                                }
                                String next = group.getNextCommentsKey();
                                nextKey[0] = keyToLoad.equals(next) ? null : next;
                            }
                            emptyPages[0] = adapter.getItemCount() == before ? emptyPages[0] + 1 : 0;
                            // A blank page may still carry a token; a few in a row means the end.
                            if (emptyPages[0] >= 3) {
                                nextKey[0] = null;
                            }
                            if (adapter.getItemCount() == before && !TextUtils.isEmpty(nextKey[0])) {
                                self.run();
                                return;
                            }
                            loading.setVisibility(View.GONE);
                            if (adapter.getItemCount() == 0) {
                                empty.setText(R.string.mobile_shorts_no_comments);
                                empty.setVisibility(View.VISIBLE);
                            }
                        },
                        error -> {
                            isLoading[0] = false;
                            nextKey[0] = keyToLoad; // the next scroll asks again
                            loading.setVisibility(View.GONE);
                            if (adapter.getItemCount() == 0) {
                                empty.setText(R.string.mobile_shorts_comments_error);
                                empty.setVisibility(View.VISIBLE);
                            }
                        });
            }
        };

        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy > 0 && !isLoading[0] && !TextUtils.isEmpty(nextKey[0])) {
                    int lastVisible = lm.findLastVisibleItemPosition();
                    if (lastVisible >= adapter.getItemCount() - 5) {
                        loadNext.run();
                    }
                }
            }
        });

        dialog.setOnDismissListener(d -> {
            RxHelper.disposeActions(activeRequest[0]);
            if (onDismiss != null) {
                onDismiss.run();
            }
        });

        dialog.show();
        loadNext.run();
    }

    private static final class CommentAdapter extends RecyclerView.Adapter<CommentHolder> {
        private final List<CommentItem> mItems = new ArrayList<>();

        void append(@NonNull List<CommentItem> more) {
            int start = mItems.size();
            for (CommentItem item : more) {
                if (item != null && !TextUtils.isEmpty(item.getMessage())) {
                    mItems.add(item);
                }
            }
            if (mItems.size() > start) {
                notifyItemRangeInserted(start, mItems.size() - start);
            }
        }

        @Override
        public int getItemCount() {
            return mItems.size();
        }

        @NonNull
        @Override
        public CommentHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_shorts_comment, parent, false);
            return new CommentHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull CommentHolder holder, int position) {
            holder.bind(mItems.get(position));
        }
    }

    private static final class CommentHolder extends RecyclerView.ViewHolder {
        private final ImageView mAvatar;
        private final TextView mAuthor;
        private final TextView mDate;
        private final TextView mBody;
        private final TextView mLikes;

        CommentHolder(@NonNull View itemView) {
            super(itemView);
            mAvatar = itemView.findViewById(R.id.shorts_comment_avatar);
            mAuthor = itemView.findViewById(R.id.shorts_comment_author);
            mDate = itemView.findViewById(R.id.shorts_comment_date);
            mBody = itemView.findViewById(R.id.shorts_comment_body);
            mLikes = itemView.findViewById(R.id.shorts_comment_likes);
        }

        void bind(@NonNull CommentItem item) {
            mAuthor.setText(item.getAuthorName() != null ? item.getAuthorName() : "");
            String date = item.getPublishedDate();
            if (!TextUtils.isEmpty(date)) {
                mDate.setText("· " + date);
                mDate.setVisibility(View.VISIBLE);
            } else {
                mDate.setVisibility(View.GONE);
            }
            mBody.setText(item.getMessage() != null ? item.getMessage() : "");

            String likes = item.getLikeCount();
            if (!TextUtils.isEmpty(likes) && !"0".equals(likes.trim())) {
                mLikes.setText(likes);
                mLikes.setVisibility(View.VISIBLE);
            } else {
                mLikes.setVisibility(View.GONE);
            }

            if (!TextUtils.isEmpty(item.getAuthorPhoto())) {
                Glide.with(mAvatar)
                        .load(item.getAuthorPhoto())
                        .circleCrop()
                        .placeholder(R.drawable.ic_watch_channel_placeholder)
                        .into(mAvatar);
            } else {
                mAvatar.setImageResource(R.drawable.ic_watch_channel_placeholder);
            }
        }
    }
}
