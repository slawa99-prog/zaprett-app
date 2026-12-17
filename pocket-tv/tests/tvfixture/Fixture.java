package com.google.android.youtube.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

/**
 * Local TV activity for a disposable AOSP runner. Exposes real MediaSession
 * and SurfaceView data, never fetches a network video or touches an account.
 */
public final class Fixture extends Activity implements SurfaceHolder.Callback {
    private final Handler handler = new Handler();
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable tick = new Runnable() {
        @Override public void run() { draw(); }
    };
    private SurfaceHolder output;
    private MediaSession session;
    private long started, startPosition, updatedAt;
    private int count;
    private boolean frozen;
    private boolean resumed;

    private void write(String name, String content, boolean append) {
        try (FileWriter file = new FileWriter(new File(getFilesDir(), name), append)) {
            file.write(content);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void event(String what) {
        write("events", SystemClock.elapsedRealtime() + " " + what + "\n", true);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        SurfaceView view = new SurfaceView(this);
        view.getHolder().setFixedSize(640, 360);
        view.getHolder().addCallback(this);
        setContentView(view);
    }

    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        Uri link = getIntent().getData();
        if (!Intent.ACTION_VIEW.equals(getIntent().getAction()) || link == null ||
                !"www.youtube.com".equals(link.getHost()) || !"/watch".equals(link.getPath())) {
            throw new IllegalArgumentException("Expected video deep link");
        }
        String id = link.getQueryParameter("v");
        String time = link.getQueryParameter("t");
        startPosition = time == null ? 0 : 1000L * Long.parseLong(time.replace("s", ""));
        boolean primary = "aqz-KE-bpKQ".equals(id);
        if (!primary && !"M7lc1UVf-VE".equals(id)) throw new IllegalArgumentException("Unknown test clip");
        String title = primary ? "Big Buck Bunny 60fps 4K - Official Blender Foundation Short Film" :
                "YouTube Developers Live: Embedded Web Player Customization";
        frozen = new File(getFilesDir(), "freeze").exists();
        boolean noSession = primary && startPosition < 86000L &&
                new File(getFilesDir(), "no-session-first-two").exists();
        event("launch " + id + " " + startPosition + (noSession ? " waiting" : frozen ? " frozen" : " moving"));
        write("frames", "", false);
        if (noSession) {
            count = 0;
            return;
        }
        session = new MediaSession(this, "TV fixture");
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, id)
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "SV QA")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, primary ? 634000L : 1344000L).build());
        session.setActive(true);
        count = 0;
        started = updatedAt = 0;
        resumed = true;
        handler.post(tick);
    }

    private void draw() {
        if (!resumed) return;
        if (output != null && output.getSurface().isValid()) {
            long now = SystemClock.elapsedRealtime();
            if (started == 0) started = now;
            // Keep the advertised position moving even when the surface freezes.
            if (now - updatedAt >= 400) {
                session.setPlaybackState(new PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)
                        .setState(PlaybackState.STATE_PLAYING, startPosition + now - started, 1f, now).build());
                updatedAt = now;
            }
            if (!frozen || count < 2) {
                Canvas frame = output.lockCanvas();
                if (frame != null) {
                    try {
                        frame.drawColor(Color.rgb(12, 24, 43));
                        brush.setColor(Color.rgb(77, 227, 181));
                        float x = 70 + 500 * (float)(0.5 + 0.5 * Math.sin((now - started) / 625.0));
                        frame.drawCircle(x, 160, 30f, brush);
                        brush.setTextSize(20);
                        frame.drawText("Offline QA  /  TV playback  /  " + (now - started) / 1000 + " s", 50, 275, brush);
                    } finally {
                        output.unlockCanvasAndPost(frame);
                    }
                    write("frames", System.nanoTime() + "\n", true);
                    if (count++ == 0) event("first");
                }
            }
        }
        handler.postDelayed(tick, 40);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { output = holder; }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) { output = null; }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(tick);
        event("paused " + count);
        if (session != null) {
            session.release();
            session = null;
        }
        super.onPause();
    }
}
