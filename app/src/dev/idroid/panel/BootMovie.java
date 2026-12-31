// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;

import java.io.IOException;

/** One cold boot. The panel underneath continues to render and handle readiness. */
final class BootMovie extends FrameLayout implements TextureView.SurfaceTextureListener {
    private final TextureView video;
    private final Runnable timeout = this::dismiss;
    private MediaPlayer player;
    private boolean foreground, attached, prepared, playing, closed;

    BootMovie(FrameLayout root, boolean foreground) {
        super(root.getContext());
        this.foreground = foreground;
        setBackgroundColor(Color.BLACK);
        setContentDescription(getContext().getString(R.string.boot_skip_movie));
        setOnClickListener(v -> dismiss());
        video = new TextureView(getContext());
        video.setSurfaceTextureListener(this);
        addView(video, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        root.addView(this, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        syncPlayback();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (closed) return;
        fit(width, height);
        Surface surface = new Surface(texture);
        try {
            if (player == null) {
                player = new MediaPlayer();
                player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
                try (AssetFileDescriptor fd = getResources().openRawResourceFd(R.raw.idroid_boot)) {
                    if (fd == null) throw new IOException("Compressed boot movie");
                    player.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
                }
                player.setOnErrorListener((mp, what, extra) -> {
                    Log.w("iDroid", "Boot movie error " + what + "/" + extra);
                    if (player == mp) dismiss();
                    return true;
                });
                player.setOnCompletionListener(mp -> { if (player == mp) dismiss(); });
                player.setOnPreparedListener(mp -> {
                    if (player != mp || closed) return;
                    prepared = true;
                    syncPlayback();
                });
                player.setSurface(surface);
                player.prepareAsync();
            } else {
                // Keep the decoder and its playback position across a surface replacement.
                player.setSurface(surface);
            }
            attached = true;
            syncPlayback();
        } catch (IOException | RuntimeException e) {
            Log.w("iDroid", "Cannot open boot movie", e);
            post(timeout);
        } finally {
            surface.release();
        }
    }

    void foreground(boolean active) {
        foreground = active;
        syncPlayback();
    }

    private void syncPlayback() {
        removeCallbacks(timeout);
        if (closed) return;
        try {
            if (!foreground || !attached || !prepared) {
                if (playing) player.pause();
                playing = false;
                // Decoding and a missing surface get a separate budget from playback.
                if (foreground) postDelayed(timeout, 15000);
            } else if (!playing) {
                player.start();
                playing = true;
            }
            if (playing) {
                int duration = player.getDuration();
                long remaining = duration > 0 ? Math.max(0, duration - player.getCurrentPosition()) : 15000;
                postDelayed(timeout, remaining + 6000L);
            }
        } catch (RuntimeException e) {
            Log.w("iDroid", "Cannot play boot movie", e);
            post(timeout);
        }
    }

    private void fit(int width, int height) {
        if (width <= 0 || height <= 0) return;
        // The supplied 394 x 854 clip has 98 black rows at each end. Fill a phone
        // vertically without cutting any picture. For a wide window use black side bars.
        float x = Math.min(1f, height * (394f / 658f) / width);
        Matrix matrix = new Matrix();
        matrix.setScale(x, 854f / 658f, width / 2f, height / 2f);
        video.setTransform(matrix);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) { fit(w, h); }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        attached = false;
        syncPlayback();
        if (player != null) {
            try {
                player.setSurface(null);
            } catch (RuntimeException e) {
                Log.w("iDroid", "Cannot detach boot movie", e);
                post(timeout);
            }
        }
        return true;
    }

    void dismiss() {
        if (closed) return;
        closed = true;
        removeCallbacks(timeout);
        if (player != null) {
            player.release();
            player = null;
        }
        if (getParent() instanceof FrameLayout) ((FrameLayout) getParent()).removeView(this);
    }
}
