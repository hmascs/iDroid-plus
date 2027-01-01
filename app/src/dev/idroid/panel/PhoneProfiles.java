// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** A persistent choice within Device.PHONE. Switching never renames or reuses another phone's root. */
final class PhoneProfiles {
    private PhoneProfiles() {}

    private static volatile PhoneProfile selected;

    private static Path choice(Context c) {
        return new File(c.getFilesDir(), "phone-model").toPath();
    }

    static PhoneProfile current(Context c) {
        PhoneProfile profile = selected;
        if (profile != null && !WatchActivity.companion) return profile;
        synchronized (PhoneProfiles.class) {
            if (selected != null && !WatchActivity.companion) return selected;
            try {
                profile = PhoneProfile.forModel(new String(Files.readAllBytes(choice(c)), StandardCharsets.UTF_8).trim());
            } catch (IOException missing) {
                profile = null;
            }
            if (profile == null || !profile.supported()) profile = PhoneProfile.IPHONE_14;
            if (!WatchActivity.companion) selected = profile;
            return profile;
        }
    }

    /** Never derive a path from external input. Short components also leave room for Unix sockets. */
    static File home(Context c, PhoneProfile profile) {
        if (profile == null) throw new IllegalArgumentException("Unsupported phone");
        switch (profile) {
            case IPHONE_14: return c.getFilesDir();
            case IPHONE_14_PLUS: return new File(c.getFilesDir(), "p148");
            case IPHONE_13_PRO_MAX: return new File(c.getFilesDir(), "p143");
            case IPHONE_SE_3: return new File(c.getFilesDir(), "p146");
            case IPHONE_14_PRO: return new File(c.getFilesDir(), "p152");
            case IPHONE_14_PRO_MAX: return new File(c.getFilesDir(), "p153");
        }
        throw new IllegalArgumentException("Unsupported phone");
    }

    static boolean installed(Context c, PhoneProfile profile) {
        return profile != null && profile.supported() && new File(home(c, profile), "root/sbin/launchd").isFile();
    }

    private static boolean busy(Context c) {
        return Device.current(c) != Device.PHONE || WatchActivity.companion
                || DownloadService.running() || DownloadService.installing() || DownloadService.cleaning()
                || Installer.busy() || SystemDeletion.running || SystemMaintenance.active != null
                || Kernel.running(c) || Kernel.companionRunning(c);
    }

    /** Called off the UI thread after the current guest has stopped. */
    static void select(Context c, PhoneProfile target) throws IOException {
        if (target == null || !target.supported()) throw new IllegalArgumentException("Unsupported phone");
        synchronized (Kernel.class) {
            if (current(c) == target) return;
            IOException failure = WatchActivity.locked(c, () -> {
                if (busy(c)) return new IOException(c.getString(R.string.settings_device_busy));
                File previous = home(c, current(c));
                File next = home(c, target);
                if (!next.isDirectory() && !next.mkdirs() && !next.isDirectory())
                    return new IOException("Cannot create phone directory");
                if (Files.isSymbolicLink(next.toPath())) return new IOException("Invalid phone directory");
                GuestFiles.cancelAppCryptexBackfill(new File(previous, "root"));
                if (busy(c)) return new IOException(c.getString(R.string.settings_device_busy));
                AndroidFolder.stop(Device.PHONE);
                try {
                    publish(c, target);
                } catch (IOException e) {
                    return e;
                }
                FirmwareDownload.resetStatus();
                FirmwareInstall.status.phase = FirmwareInstall.Phase.IDLE;
                FirmwareInstall.status.error = null;
                SystemMaintenance.result = null;
                return null;
            });
            if (failure != null) throw failure;
        }
    }

    private static synchronized void publish(Context c, PhoneProfile target) throws IOException {
        Path choice = choice(c);
        Path tmp = Files.createTempFile(choice.getParent(), "phone-model.", ".tmp");
        try {
            Files.write(tmp, target.model.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, choice, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            selected = target;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
