package com.liskovsoft.smartyoutubetv2.tv.gentv;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.util.Log;

import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.service.VideoStateService.State;
import com.liskovsoft.smartyoutubetv2.common.gentv.GentvHomeContentSecurity;
import com.liskovsoft.smartyoutubetv2.common.gentv.GentvHomeContentSnapshot;
import com.liskovsoft.smartyoutubetv2.common.prefs.AppPrefs;
import com.liskovsoft.smartyoutubetv2.tv.R;

import java.util.List;

/** GHCP 1 media-grid provider with a media-row fallback. */
public final class GentvHomeContentService extends Service implements AppPrefs.ProfileChangeListener {
    private static final String TAG = "GentvHomeContent";
    private static final String BIND_ACTION = "com.gentv.tv.home.BIND_CONTENT";
    private static final int MESSAGE_REQUEST = 1;
    private static final int MESSAGE_SNAPSHOT = 2;
    private static final int MESSAGE_INVALIDATE = 3;
    private static final int PROTOCOL_MAJOR = 1;

    private HandlerThread mThread;
    private Handler mHandler;
    private Messenger mIncoming;
    private Messenger mCallback;
    private int mRequestToken;
    private static volatile String sPreparedCovers = "";
    private static volatile String sPreparingCovers = "";

    @Override
    public void onCreate() {
        super.onCreate();
        mThread = new HandlerThread("gentv-home-content");
        mThread.start();
        mHandler = new Handler(mThread.getLooper(), this::handleMessage);
        mIncoming = new Messenger(mHandler);
        AppPrefs.instance(this).addListener(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (intent == null || !BIND_ACTION.equals(intent.getAction())) {
            Log.w(TAG, "Rejected bind with unexpected action");
            return null;
        }
        Log.i(TAG, "Bound by GHCP host");
        return mIncoming.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        mCallback = null;
        mRequestToken = 0;
        return false;
    }

    private boolean handleMessage(Message request) {
        if (request.what != MESSAGE_REQUEST || request.replyTo == null) {
            Log.w(TAG, "Ignored malformed request");
            return true;
        }
        String callerPackage = GentvHomeContentSecurity.resolveTrustedHostPackage(this, request.sendingUid);
        if (callerPackage == null) {
            Log.w(TAG, "Rejected request uid=" + request.sendingUid);
            return true;
        }

        Bundle requestData = request.getData();
        if (requestData == null || requestData.getInt("protocolMajor", -1) != PROTOCOL_MAJOR) {
            Log.w(TAG, "Rejected protocol version");
            return true;
        }

        mCallback = request.replyTo;
        mRequestToken = request.arg1;

        try {
            String actionSecret = GentvHomeContentSecurity.getActionSecret(this);
            List<State> states = VideoStateService.instance(this).getStates();
            int stateCount = states.size();
            String coverKey = GentvCoverProvider.coverKey(states);
            boolean coversReady = coverKey.equals(sPreparedCovers);
            prepareCovers(states);
            String snapshot = GentvHomeContentSnapshot.build(
                    states,
                    getPackageName(),
                    getString(R.string.gentv_continue_watching),
                    getString(R.string.gentv_nothing_to_continue),
                    getString(R.string.gentv_no_recent_videos),
                    actionSecret,
                    requestData.getBoolean("mediaGrid", false),
                    getString(R.string.gentv_more_videos),
                    getString(R.string.gentv_earlier_watched),
                    coversReady);

            // Host identity or profile state may change while the private snapshot is built.
            // Never return content produced for a session that is no longer current.
            if (!callerPackage.equals(GentvHomeContentSecurity.resolveTrustedHostPackage(this, request.sendingUid))
                    || actionSecret == null
                    || !actionSecret.equals(GentvHomeContentSecurity.getActionSecret(this))) {
                invalidate();
                return true;
            }

            Message response = Message.obtain(null, MESSAGE_SNAPSHOT);
            response.arg1 = request.arg1;
            Bundle responseData = new Bundle();
            responseData.putString("snapshot", snapshot);
            response.setData(responseData);
            request.replyTo.send(response);
            Log.i(TAG, "Snapshot sent token=" + request.arg1
                    + " states=" + stateCount + " chars=" + snapshot.length());
        } catch (Exception error) {
            Log.w(TAG, "Snapshot failed: " + error.getClass().getSimpleName());
            // GenTV safely times out and keeps the ordinary launcher visible.
        }

        return true;
    }

    private void prepareCovers(List<State> states) {
        String key = GentvCoverProvider.coverKey(states);
        if (key.isEmpty() || key.equals(sPreparedCovers) || key.equals(sPreparingCovers)) {
            return;
        }
        sPreparingCovers = key;
        GentvCoverProvider.prefetch(this, states, () -> {
            Handler handler = mHandler;
            if (handler == null) {
                return;
            }
            handler.post(() -> {
                if (!key.equals(sPreparingCovers)) {
                    return;
                }
                sPreparingCovers = "";
                sPreparedCovers = key;
                Log.i(TAG, "Covers prepared; refreshing GHCP snapshot");
                invalidate();
            });
        });
    }

    private void invalidate() {
        Messenger callback = mCallback;
        int token = mRequestToken;
        mCallback = null;
        mRequestToken = 0;
        if (callback == null) {
            return;
        }

        try {
            Message invalidation = Message.obtain(null, MESSAGE_INVALIDATE);
            invalidation.arg1 = token;
            callback.send(invalidation);
        } catch (Exception ignored) {
            // The host session has already ended.
        }
    }

    @Override
    public void onProfileChanged() {
        GentvHomeContentSecurity.rotateActionSecret(this);
        if (mHandler != null) {
            mHandler.post(this::invalidate);
        }
    }

    @Override
    public void onDestroy() {
        AppPrefs.instance(this).removeListener(this);
        invalidate();
        mThread.quitSafely();
        super.onDestroy();
    }
}
