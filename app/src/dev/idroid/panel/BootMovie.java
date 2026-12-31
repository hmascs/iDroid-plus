// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;

import java.io.IOException;

/** One cold boot. The panel underneath continues to render and handle readiness. */
final class BootMovie extends FrameLayout implements TextureView.SurfaceTextureListener {
    private final TextureView video;
    private MediaPlayer player;
    private boolean closed;
    private final Runnable timeout = this::dismiss;

    BootMovie(FrameLayout root) {
        super(root.getContext());
        setBackgroundColor(Color.BLACK);
        setOnClickListener(v -> dismiss());
        video = new TextureView(getContext());
        video.setSurfaceTextureListener(this);
        addView(video, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
        root.addView(this);
        // A decoder that never prepares or finishes must not hide a boot or its diagnostics.
        postDelayed(timeout, 15000);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (closed || player != null) return;
        try (AssetFileDescriptor fd = getResources().openRawResourceFd(R.raw.idroid_boot)) {
            if (fd == null) throw new IOException("Compressed boot movie");
            MediaPlayer p = player = new MediaPlayer();
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            Surface surface = new Surface(texture);
            try {
                p.setSurface(surface);
            } finally {
                surface.release();
            }
            p.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            p.setOnErrorListener((mp, what, extra) -> {
                Log.w("iDroid", "Boot movie error " + what + "/" + extra);
                dismiss();
                return true;
            });
            p.setOnCompletionListener(mp -> dismiss());
            p.setOnPreparedListener(mp -> {
                if (player != mp) return;
                try {
                    fit(mp.getVideoWidth(), mp.getVideoHeight());
                    mp.start();
                } catch (RuntimeException e) {
                    Log.w("iDroid", "Cannot start boot movie", e);
                    dismiss();
                }
            });
            p.prepareAsync();
        } catch (IOException | RuntimeException e) {
            Log.w("iDroid", "Cannot open boot movie", e);
            post(timeout);
        }
    }

    private int movieWidth, movieHeight;

    private void fit(int width, int height) {
        movieWidth = width;
        movieHeight = height;
        if (width <= 0 || height <= 0 || getWidth() == 0 || getHeight() == 0) return;
        float scale = Math.min((float) getWidth() / width, (float) getHeight() / height);
        video.setLayoutParams(new LayoutParams(Math.round(width * scale), Math.round(height * scale), Gravity.CENTER));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fit(movieWidth, movieHeight);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) {}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        release();
        if (!closed) post(timeout);
        return true;
    }

    private void release() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    void dismiss() {
        if (closed) return;
        closed = true;
        removeCallbacks(timeout);
        release();
        if (getParent() instanceof FrameLayout) ((FrameLayout) getParent()).removeView(this);
    }
}
