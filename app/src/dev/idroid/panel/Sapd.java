// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

/**
 * The App Store SAP (Mescal) signing helper (tools/sapd), packaged as libsapd.so
 * alongside libgpuhost.so and launched beside iOS on 127.0.0.1:8099.
 */
final class Sapd {
    private static final String TAG = "iDroid";
    static final String HOST = "libsapd.so";

    private Sapd() { }

    static Process start(Context c, File home) {
        File exe = new File(c.getApplicationInfo().nativeLibraryDir, HOST);
        if (!exe.exists()) {
            Log.w(TAG, "sapd binary missing: " + exe);
            return null;
        }
        File sapdHome = new File(home, "sapd-home");
        new File(sapdHome, "tmp").mkdirs();
        installAppleAssets(c, sapdHome);
        File log = new File(home, "sapd.log");
        if (log.length() > (2L << 20)) log.delete();
        List<String> cmd = Arrays.asList(exe.getPath(), "serve");
        try {
            ProcessBuilder b = new ProcessBuilder(cmd)
                    .directory(sapdHome)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log));
            b.environment().put("SAPD_HOME", sapdHome.getPath());
            b.environment().put("HOME", sapdHome.getPath());
            b.environment().put("TMPDIR", new File(sapdHome, "tmp").getPath());
            return b.start();
        } catch (IOException e) {
            Log.w(TAG, "sapd did not start", e);
            return null;
        }
    }

    /**
     * Unpacks the four pinned Apple SAP files bundled under assets/sapd (fetched at build
     * time) into the cache directory sapd reads, so signing works without swcdn.apple.com.
     * A partial or failed copy is harmless: sapd verifies sizes and digests and falls back
     * to downloading the set itself.
     */
    private static void installAppleAssets(Context c, File sapdHome) {
        final String[] names = { "CommerceKit", "CommerceCore", "CoreFP", "CoreFP.icxs" };
        final long[] sizes = { 3271840L, 207744L, 29014912L, 5288352L };
        File cache = new File(sapdHome, "Library/Caches/ipatool/sap/apple-assets-v2");
        if (!cache.mkdirs() && !cache.isDirectory()) return;
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            File target = new File(cache, name);
            if (target.isFile() && target.length() == sizes[i]) continue;
            File tmp = new File(cache, "." + name + ".tmp");
            try (InputStream in = c.getAssets().open("sapd/" + name);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                long total = 0L;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                out.getFD().sync();
                if (total != sizes[i]) throw new IOException("unexpected size " + total + " for " + name);
                if (!tmp.renameTo(target)) throw new IOException("cannot rename " + tmp);
            } catch (IOException e) {
                tmp.delete();
                Log.w(TAG, "sapd bundled asset unavailable: " + name, e);
                return;
            }
        }
    }
}
