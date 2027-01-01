// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.CancellationSignal;
import android.util.Log;

import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Answers the guest's Touch ID prompts with Android's own fingerprint prompt.
 *
 * While Touch ID is on, ikernel boots with --touch-id and its /dev/annibale-fp driver serves
 * the Mesa plugin (libBKDM1.dylib) inside biometrickitd. Each enroll step and each match opens
 * {@code <home>/biometric.sock} beside the guest root and sends one line,
 * {@code "AUTH <enroll|match> <timeout-ms>\n"}; this link runs BiometricPrompt for the
 * activity on screen and writes back {@code "1\n"} when a fingerprint was accepted or
 * {@code "0\n"} otherwise (cancelled, denied, timed out, or no prompt possible). Shutting the
 * connection down (the guest's kIocCancel) cancels the prompt. It exists only while the
 * activity is started, like HapticLink.
 */
final class BiometricHost implements Closeable {
    private static final String TAG = "iDroidBiometric";
    private static final int MAX_LINE = 128;
    private static final int MAX_TIMEOUT_MS = 30_000;
    private static final int EXTRA_WAIT_MS = 2_000;

    private final Activity activity;
    private final LocalSocket bound;
    private final LocalServerSocket listener;
    private final Object askLock = new Object();   // one BiometricPrompt at a time
    private final Object promptLock = new Object();
    private volatile boolean closed;
    private CancellationSignal prompt;  // the one showing, under promptLock
    private LocalSocket current;        // the newest connection, under this

    /** Null unless this is a phone with Touch ID on (BiometricLink.enabled). */
    static BiometricHost open(Activity activity) {
        Context c = activity.getApplicationContext();
        if (Device.current(c) != Device.PHONE || !BiometricLink.enabled(c)) return null;
        try {
            return new BiometricHost(activity, new File(Device.current(c).home(c), "biometric.sock"));
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "cannot serve Touch ID prompts", e);
            return null;
        }
    }

    private BiometricHost(Activity activity, File path) throws IOException {
        this.activity = activity;
        File home = path.getParentFile();
        if (home != null && !home.isDirectory()) home.mkdirs();
        path.delete();  // only here: the previous link's socket, if it outlived it
        LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_STREAM);
        LocalServerSocket server;
        try {
            socket.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            server = new LocalServerSocket(socket.getFileDescriptor());
        } catch (IOException e) {
            try { socket.close(); } catch (IOException ignored) { }
            throw e;
        }
        bound = socket;
        listener = server;
        Thread t = new Thread(this::accept, "biometric-link");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() {
        closed = true;
        synchronized (promptLock) {
            if (prompt != null) {
                prompt.cancel();
                prompt = null;
            }
        }
        synchronized (this) {
            shutdown(bound.getFileDescriptor());
            if (current != null) shutdown(current.getFileDescriptor());
        }
    }

    private static void shutdown(FileDescriptor fd) {
        try { android.system.Os.shutdown(fd, android.system.OsConstants.SHUT_RDWR); }
        catch (android.system.ErrnoException ignored) { }
    }

    private void accept() {
        try {
            while (!closed) {
                LocalSocket peer = listener.accept();
                Thread t = new Thread(() -> serve(peer), "biometric-link-client");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException e) {
            if (!closed) Log.w(TAG, "Touch ID listener stopped", e);
        } finally {
            try { listener.close(); } catch (IOException ignored) { }
            try { bound.close(); } catch (IOException ignored) { }
        }
    }

    private void serve(LocalSocket peer) {
        try (LocalSocket client = peer) {
            if (closed) return;
            if (client.getPeerCredentials().getUid() != android.os.Process.myUid()) return;
            synchronized (this) {
                if (closed) return;
                current = client;
            }
            try {
                InputStream in = client.getInputStream();
                OutputStream out = client.getOutputStream();
                String line = readLine(in);
                if (line == null) return;
                String[] parts = line.trim().split("\\s+");
                if (parts.length != 3 || !parts[0].equals("AUTH") ||
                        !(parts[1].equals("enroll") || parts[1].equals("match"))) {
                    reply(out, false);
                    return;
                }
                int timeoutMs;
                try {
                    timeoutMs = Integer.parseInt(parts[2]);
                } catch (NumberFormatException e) {
                    reply(out, false);
                    return;
                }
                if (timeoutMs <= 0 || timeoutMs > MAX_TIMEOUT_MS) timeoutMs = MAX_TIMEOUT_MS;
                boolean ok;
                synchronized (askLock) {
                    ok = closed ? false : ask(in, timeoutMs);
                }
                reply(out, ok);
            } finally {
                synchronized (this) {
                    if (current == client) current = null;
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!closed) Log.w(TAG, "Touch ID prompt connection", e);
        }
    }

    private boolean ask(InputStream in, int timeoutMs) {
        final ArrayBlockingQueue<Boolean> result = new ArrayBlockingQueue<>(1);
        final AtomicBoolean once = new AtomicBoolean();
        final CancellationSignal[] signal = new CancellationSignal[1];
        final java.util.function.Consumer<Boolean> finish = ok -> {
            if (once.compareAndSet(false, true)) result.offer(ok);
        };
        // The guest's kIocCancel shuts its end of this connection: reading end of stream
        // cancels the prompt without waiting for the timeout.
        Thread watch = new Thread(() -> {
            try {
                while (in.read() >= 0) {
                    if (once.get()) return;
                }
            } catch (IOException ignored) { }
            if (once.compareAndSet(false, true)) {
                synchronized (promptLock) {
                    if (signal[0] != null) signal[0].cancel();
                }
                result.offer(false);
            }
        }, "biometric-link-watch");
        watch.setDaemon(true);
        watch.start();
        activity.runOnUiThread(() -> {
            if (closed) {
                finish.accept(false);
                return;
            }
            CancellationSignal s = BiometricLink.authenticateCancellable(activity,
                    ok -> finish.accept(ok));
            synchronized (promptLock) {
                signal[0] = s;
                prompt = s;
                if (once.get() && s != null) s.cancel();
            }
        });
        Boolean ok = null;
        try {
            ok = result.poll(timeoutMs + EXTRA_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (ok == null) {
            if (once.compareAndSet(false, true)) result.offer(false);
            ok = false;
        }
        synchronized (promptLock) {
            if (prompt != null && prompt == signal[0]) prompt = null;
            if (!Boolean.TRUE.equals(ok) && signal[0] != null) signal[0].cancel();
        }
        return Boolean.TRUE.equals(ok);
    }

    private static void reply(OutputStream out, boolean ok) throws IOException {
        out.write((ok ? "1\n" : "0\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (;;) {
            int b = in.read();
            if (b < 0) return line.length() == 0 ? null : line.toString();
            if (b == '\n') return line.toString();
            if (line.length() >= MAX_LINE) return null;
            line.append((char) b);
        }
    }
}
