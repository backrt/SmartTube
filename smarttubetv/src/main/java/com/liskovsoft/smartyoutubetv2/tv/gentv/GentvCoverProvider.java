package com.liskovsoft.smartyoutubetv2.tv.gentv;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.FutureTarget;
import com.bumptech.glide.request.RequestOptions;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;
import com.liskovsoft.smartyoutubetv2.common.gentv.GentvHomeContentSecurity;
import com.liskovsoft.smartyoutubetv2.common.utils.ClickbaitRemover;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Read-only GHCP cover bridge. Provider reads must return immediately because
 * GenTV starts all image deadlines together but only has two image workers.
 * Network prefetch therefore happens separately before a GHCP invalidation.
 */
public final class GentvCoverProvider extends ContentProvider {
    private static final String TAG = "GentvCover";
    private static final int MAX_PREFETCH_ITEMS = 9;
    private static final long MAX_IMAGE_BYTES = 2L * 1024L * 1024L;
    private static final long LOOKUP_BUDGET_MS = 250L;
    private static final long PREFETCH_BUDGET_MS = 15_000L;
    private static final RequestOptions CACHE_ONLY =
            new RequestOptions().onlyRetrieveFromCache(true);

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null
                || (!"r".equals(mode) && !"rt".equals(mode))
                || GentvHomeContentSecurity.resolveTrustedHostPackage(context, Binder.getCallingUid()) == null) {
            throw new FileNotFoundException("Caller is not allowed");
        }

        List<String> segments = uri.getPathSegments();
        if (segments.size() != 2 || !"cover".equals(segments.get(0))) {
            throw new FileNotFoundException("Unknown cover");
        }

        State state = VideoStateService.instance(context).getByVideoId(segments.get(1));
        Video video = state != null ? state.video : null;
        String originalUrl = video != null ? video.getCardImageUrl() : null;
        if (stableThumbnailUrl(video) == null) {
            throw new FileNotFoundException("Cover is unavailable");
        }

        Set<String> candidates = new LinkedHashSet<>();
        candidates.add(stableThumbnailUrl(video));
        candidates.add(originalUrl);
        candidates.add(ClickbaitRemover.updateThumbnail(video, ClickbaitRemover.THUMB_QUALITY_START));
        candidates.add(ClickbaitRemover.updateThumbnail(video, ClickbaitRemover.THUMB_QUALITY_MIDDLE));
        candidates.add(ClickbaitRemover.updateThumbnail(video, ClickbaitRemover.THUMB_QUALITY_END));

        long deadline = SystemClock.elapsedRealtime() + LOOKUP_BUDGET_MS;
        for (String candidate : candidates) {
            if (candidate == null || SystemClock.elapsedRealtime() >= deadline) {
                continue;
            }

            FutureTarget<File> target = null;
            try {
                target = Glide.with(context)
                        .downloadOnly()
                        .load(candidate)
                        .apply(CACHE_ONLY)
                        .submit();
                long remaining = Math.max(1L, deadline - SystemClock.elapsedRealtime());
                File image = target.get(remaining, TimeUnit.MILLISECONDS);
                if (image != null && image.isFile()
                        && image.length() > 0 && image.length() <= MAX_IMAGE_BYTES) {
                    Log.i(TAG, "Cover served id=" + video.videoId
                            + " bytes=" + image.length());
                    return ParcelFileDescriptor.open(
                            image, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            } catch (Exception error) {
                Log.d(TAG, "Cover cache miss id=" + video.videoId);
            } finally {
                if (target != null) {
                    Glide.with(context).clear(target);
                }
            }
        }

        Log.w(TAG, "Cover unavailable id=" + video.videoId);
        throw new FileNotFoundException("Cover is unavailable");
    }

    static String coverKey(List<State> states) {
        StringBuilder key = new StringBuilder();
        for (Video video : recentCoverVideos(states)) {
            key.append(video.videoId).append(';');
        }
        return key.toString();
    }

    static void prefetch(Context context, List<State> states, Runnable complete) {
        if (context == null || states == null) {
            if (complete != null) {
                complete.run();
            }
            return;
        }

        Context appContext = context.getApplicationContext();
        List<Video> videos = recentCoverVideos(states);
        new Thread(() -> {
            List<FutureTarget<File>> targets = new ArrayList<>();
            long deadline = SystemClock.elapsedRealtime() + PREFETCH_BUDGET_MS;
            try {
                for (Video video : videos) {
                    targets.add(Glide.with(appContext)
                            .downloadOnly()
                            .load(stableThumbnailUrl(video))
                            .submit());
                }
                for (FutureTarget<File> target : targets) {
                    long remaining = Math.max(1L, deadline - SystemClock.elapsedRealtime());
                    target.get(remaining, TimeUnit.MILLISECONDS);
                }
            } catch (Exception error) {
                Log.w(TAG, "Cover prefetch incomplete: "
                        + error.getClass().getSimpleName());
            } finally {
                for (FutureTarget<File> target : targets) {
                    Glide.with(appContext).clear(target);
                }
                if (complete != null) {
                    complete.run();
                }
            }
        }, "gentv-cover-prefetch").start();
    }

    private static List<Video> recentCoverVideos(List<State> states) {
        List<Video> videos = new ArrayList<>();
        if (states == null) {
            return videos;
        }
        Set<String> videoIds = new LinkedHashSet<>();
        for (int index = states.size() - 1;
             index >= 0 && videoIds.size() < MAX_PREFETCH_ITEMS;
             index--) {
            State state = states.get(index);
            Video video = state != null ? state.video : null;
            String stableUrl = stableThumbnailUrl(video);
            if (stableUrl == null || !videoIds.add(video.videoId)) {
                continue;
            }
            videos.add(video);
        }
        return videos;
    }

    private static String stableThumbnailUrl(Video video) {
        if (video == null || video.videoId == null || video.videoId.isEmpty()) {
            return null;
        }
        return "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
    }

    @Override
    public String getType(Uri uri) {
        return "image/*";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
