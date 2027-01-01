// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * The second half of a system's deletion: the files that Kernel.deleteSystem moved aside go in the
 * background, some gigabytes of them, also where the app was ended in it. The deletion progress is
 * kept here for the dedicated progress screen.
 */
final class SystemDeletion {
    /** Written on the main thread, also read by a phone switch on a worker. */
    static volatile boolean running;
    /** True while the dedicated deletion screen is on top, so no other screen may take over. */
    static volatile boolean screen;
    static volatile boolean finished;
    static volatile boolean failed;
    static volatile long totalBytes;
    static volatile long doneBytes;
    static volatile long freedBytes;

    private SystemDeletion() { }

    /** Clears the previous result right before a new deletion is started. */
    static void resetProgress() {
        running = true;
        finished = false;
        failed = false;
        totalBytes = 0;
        doneBytes = 0;
        freedBytes = 0;
    }

    /** Frees what a deletion the app was ended in left. In the main process, whose `running` it reads. */
    static void resume(Context c) {
        if (!running && Kernel.trash(c).exists()) finish(c.getApplicationContext(), null, true);
    }

    /** Frees what was moved aside, and says how much when it is done, or `failed`, if not null, instead. */
    static void finish(Context app, String failed) {
        finish(app, failed, true);
    }

    static void finish(Context app, String failed, boolean notify) {
        running = true;
        finished = false;
        SystemDeletion.failed = false;
        totalBytes = 0;
        doneBytes = 0;
        freedBytes = 0;
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            long total = treeSize(Kernel.trash(app));
            totalBytes = total;
            long before = Setup.freeStorage(app);
            boolean gone = Kernel.finishDeleting(app, bytes -> {
                synchronized (SystemDeletion.class) {
                    doneBytes = Math.min(total, doneBytes + bytes);
                }
            });
            long freed = Math.max(0, Setup.freeStorage(app) - before);
            main.post(() -> {
                freedBytes = freed;
                finished = true;
                SystemDeletion.failed = failed != null || !gone;
                running = false;
                if (notify) {
                    String said = failed != null ? failed
                            : gone ? app.getString(R.string.settings_delete_system_done, Setup.bytes(freed))
                            : app.getString(R.string.settings_delete_system_failed);
                    Notices.show(app, said);
                }
            });
        }, "delete system files").start();
    }

    private static long treeSize(java.io.File f) {
        if (f == null || !f.exists()) return 0;
        try {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) return 0;
        } catch (Exception ignored) {
            return 0;
        }
        if (f.isDirectory()) {
            long total = 0;
            java.io.File[] all = f.listFiles();
            if (all != null) for (java.io.File c : all) total += treeSize(c);
            return total;
        }
        return f.isFile() ? f.length() : 0;
    }
}
