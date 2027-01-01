// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * More than one system of the same iPhone model, side by side.
 *
 * <p>The first system keeps the historical place, {@code <phone home>/root}. Every additional
 * system lives in its own directory, {@code <phone home>/systems/<build>/root}, so an update or
 * a delete of one never touches the files of another. Which one runs is a small preference
 * ({@link #activeKey}), read through {@link #activeHome}; switching is done while the guest is
 * stopped (Kernel.switchPhoneSystem), as choosing another device is.
 */
final class PhoneSystems {
    private static final String PREFS = "phone-systems";
    private static final String ACTIVE = "active";
    private static final String INSTALL = "install";
    private static final String KEY_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,31}";
    private static final int PICK_IPSW = 0x5359;

    /** The system the picker is choosing a local IPSW for, until its result arrives. */
    private static volatile String pickingBuild;
    private static volatile String pickingName;
    private static volatile boolean discardingSlot;

    private PhoneSystems() { }

    static final class Entry {
        /** "" for the original root; the build name for a system in systems/. */
        final String key;
        final String build, version;
        /** The directory that contains root/. */
        final File home;
        final boolean active;

        Entry(String key, String build, String version, File home, boolean active) {
            this.key = key;
            this.build = build;
            this.version = version;
            this.home = home;
            this.active = active;
        }

        /** "iOS 18.6.2" (or the system's version, or its build when the plist cannot be read). */
        String label(Context c) {
            if (version != null) return c.getString(R.string.settings_system_version, version);
            return build != null ? build : c.getString(R.string.settings_system_unknown);
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String key(Context c, String name) {
        return PhoneProfiles.current(c).key(name);
    }

    /** The phone model's historical directory (files/ or files/p148). */
    static File base(Context c) {
        return base(c, PhoneProfiles.current(c));
    }

    static File base(Context c, PhoneProfile profile) {
        return PhoneProfiles.home(c, profile);
    }

    static boolean validKey(String key) {
        return key != null && (key.isEmpty() || key.matches(KEY_PATTERN));
    }

    private static File slotIn(File base, String key) {
        if (key == null || key.isEmpty()) return base;
        if (!validKey(key)) throw new IllegalArgumentException("Invalid system slot");
        return new File(new File(base, "systems"), key);
    }

    static File slotHome(Context c, String key) {
        return slotHome(c, PhoneProfiles.current(c), key);
    }

    static File slotHome(Context c, PhoneProfile profile, String key) {
        return slotIn(base(c, profile), key);
    }

    static boolean installedAt(File home) {
        return new File(home, "root/sbin/launchd").isFile();
    }

    static boolean installedAtKey(Context c, String key) {
        return installedAtKey(c, PhoneProfiles.current(c), key);
    }

    static boolean installedAtKey(Context c, PhoneProfile profile, String key) {
        return validKey(key) && installedAt(slotHome(c, profile, key));
    }

    /** The slot holding the original root; empty when the user never switched to another. */
    static String activeKey(Context c) {
        return activeKey(c, PhoneProfiles.current(c));
    }

    static String activeKey(Context c, PhoneProfile profile) {
        String key = prefs(c).getString(profile.key(ACTIVE), "");
        return validKey(key) ? key : "";
    }

    /** The directory (containing root/) of the system that boots now. */
    static File activeHome(Context c) {
        return activeHome(c, PhoneProfiles.current(c));
    }

    static File activeHome(Context c, PhoneProfile profile) {
        File base = base(c, profile);
        String key = activeKey(c, profile);
        if (!key.isEmpty()) {
            File slot = slotIn(base, key);
            if (installedAt(slot)) return slot;
        }
        return base;
    }

    /** The target of an install under way into a new slot, or null. */
    static String pendingInstall(Context c) {
        String build = prefs(c).getString(key(c, INSTALL), null);
        if (!validKey(build) || build.isEmpty()) return null;
        // The app may end after the root is in place but before finishedInstall: the slot is
        // installed then, so the request has served and must not hold the main page or a
        // later download in the pending state.
        if (installedAt(slotHome(c, build))) {
            prefs(c).edit().remove(key(c, INSTALL)).apply();
            return null;
        }
        return build;
    }

    /** Where a download or install writes: the pending new slot, or the active system. */
    static File downloadHome(Context c) {
        String pending = pendingInstall(c);
        if (pending != null && !installedAt(slotHome(c, pending))) return slotHome(c, pending);
        return activeHome(c);
    }

    /** Starts installing {@code build} as another system of this phone model. */
    static boolean beginInstall(Context c, String build) {
        if (!validKey(build) || build.isEmpty()) return false;
        PhoneProfile profile = PhoneProfiles.current(c);
        FirmwareRelease release = profile.release(build);
        if (release == null || installedAt(slotHome(c, build))
                || build.equals(Device.installedBuild(PhoneProfiles.home(c, profile)))) return false;
        return prefs(c).edit().putString(key(c, INSTALL), build).commit();
    }

    /** Removes empty slot directories left by a deleted or abandoned extra system. */
    static void prune(Context c) {
        File systems = new File(base(c), "systems");
        File[] slots = systems.isDirectory() ? systems.listFiles() : null;
        if (slots == null) return;
        String pending = pendingInstall(c);
        for (File slot : slots) {
            if (!slot.isDirectory() || !validKey(slot.getName()) || installedAt(slot)) continue;
            if (slot.getName().equals(pending)) continue;
            String[] children = slot.list();
            if (children != null && children.length == 0) slot.delete();
        }
        String[] left = systems.list();
        if (left != null && left.length == 0) systems.delete();
    }

    /** Gives up a pending install that never started (the picker was closed, the service refused). */
    static void cancelInstall(Context c, String build) {
        if (build != null && build.equals(pendingInstall(c))) prefs(c).edit().remove(key(c, INSTALL)).apply();
    }

    /** Whether a cancelled slot's partial download is being removed (call off the UI thread). */
    static boolean discarding() { return discardingSlot; }

    /** Cancels a pending install and, in the background, removes its unfinished slot and downloads. */
    static void cancelAndDiscard(Context c, String build) {
        if (!validKey(build) || build.isEmpty()) return;
        cancelInstall(c, build);
        PhoneProfile profile = PhoneProfiles.current(c);
        if (profile.release(build) == null) return;
        File slot = slotHome(c, build);
        if (installedAt(slot) || slot.equals(activeHome(c))) return;
        // Set before returning so the main page cannot start another install during cleanup.
        discardingSlot = true;
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                FirmwareInstall.deleteTree(slot);
                prune(app);
            } finally {
                discardingSlot = false;
            }
        }, "discard install slot").start();
    }

    /** The root of {@code build} is in place: the pending request is done, the user picks it on the main page. */
    static void finishedInstall(Context c, String build) {
        if (build == null) return;
        if (build.equals(pendingInstall(c))) prefs(c).edit().remove(key(c, INSTALL)).commit();
    }

    /**
     * After an in-place upgrade of an extra slot, rename its directory to the new build so
     * the old build key no longer hides a reinstall of that system. The original root keeps
     * the empty key. Runs after the upgraded root is published and cleaned up.
     */
    static void afterUpgrade(Context c, File oldHome, String newBuild) {
        if (!validKey(newBuild) || newBuild.isEmpty()) return;
        String active = activeKey(c);
        if (active.isEmpty()) return;
        File base = base(c);
        File current = slotIn(base, active);
        if (!current.equals(oldHome) || !installedAt(current)) return;
        String target = newBuild;
        File dest = slotIn(base, target);
        for (int n = 2; dest.exists(); n++) {
            target = newBuild + "-" + n;
            dest = slotIn(base, target);
        }
        if (!current.renameTo(dest)) return;
        if (!prefs(c).edit().putString(key(c, ACTIVE), target).commit()) {
            // Keep the files reachable even if the preference could not be written.
            if (dest.renameTo(current)) return;
            prefs(c).edit().putString(key(c, ACTIVE), target).apply();
        }
    }

    /** Makes another installed system the one that boots next. Caller stops the guest first. */
    static void select(Context c, String key) throws IOException {
        if (!validKey(key) || !installedAtKey(c, key))
            throw new IOException("No installed system for slot " + key);
        if (!prefs(c).edit().putString(key(c, ACTIVE), key).commit())
            throw new IOException("Cannot save the selected system");
    }

    /** Every installed system of this phone model, the original one first. */
    static List<Entry> installed(Context c) {
        return installed(c, PhoneProfiles.current(c));
    }

    static List<Entry> installed(Context c, PhoneProfile profile) {
        List<Entry> out = new ArrayList<>();
        File base = base(c, profile);
        String active = activeKey(c, profile);
        // A stale pointer to a deleted slot is treated as the original root.
        if (!active.isEmpty() && !installedAt(slotIn(base, active))) active = "";
        if (installedAt(base)) out.add(entry("", base, active.isEmpty()));
        File systems = new File(base, "systems");
        File[] slots = systems.isDirectory() ? systems.listFiles() : null;
        if (slots != null) {
            java.util.Arrays.sort(slots, (a, b) -> a.getName().compareTo(b.getName()));
            for (File slot : slots) {
                if (!slot.isDirectory() || !validKey(slot.getName()) || !installedAt(slot)) continue;
                out.add(entry(slot.getName(), slot, slot.getName().equals(active)));
            }
        }
        return out;
    }

    private static Entry entry(String key, File home, boolean active) {
        String version = Device.installedVersion(home);
        String build = Device.installedBuild(home);
        return new Entry(key, build != null ? build : (key.isEmpty() ? null : key), version, home, active);
    }

    /** The version that boots for a model (its active slot), for the phone model picker. */
    static String installedVersion(Context c, PhoneProfile profile) {
        File base = PhoneProfiles.home(c, profile);
        String key = activeKey(c, profile);
        if (!key.isEmpty()) {
            File slot = slotIn(base, key);
            if (installedAt(slot)) {
                String version = Device.installedVersion(slot);
                if (version != null) return version;
            }
        }
        return Device.installedVersion(base);
    }

    /** Whether any system (the original or an additional slot) is installed under this model's directory. */
    static boolean installedIn(File base) {
        if (installedAt(base)) return true;
        File[] slots = new File(base, "systems").listFiles();
        if (slots != null) for (File slot : slots)
            if (slot.isDirectory() && validKey(slot.getName()) && installedAt(slot)) return true;
        return false;
    }

    /**
     * After Kernel deletes a system's root: if it was the active one, fall back to the original
     * system when installed, otherwise to another remaining slot, so no installed system is left
     * unreachable behind a stale preference.
     */
    static void systemDeleted(Context c, File deletedHome) {
        systemDeleted(c, PhoneProfiles.current(c), deletedHome);
    }

    static void systemDeleted(Context c, PhoneProfile profile, File deletedHome) {
        File base = base(c, profile);
        String active = activeKey(c, profile);
        File pointed = active.isEmpty() ? base : slotIn(base, active);
        boolean deletedActive = pointed.equals(deletedHome)
                || (!active.isEmpty() && !installedAt(pointed) && base.equals(deletedHome));
        if (!deletedActive) return;
        SharedPreferences p = prefs(c);
        p.edit().remove(profile.key(ACTIVE)).apply();
        if (installedAt(base) && !base.equals(deletedHome)) return;
        String fallback = fallbackSlot(c, profile);
        if (fallback != null) p.edit().putString(profile.key(ACTIVE), fallback).apply();
    }

    /** The newest remaining extra slot of this model, if one is installed. */
    private static String fallbackSlot(Context c, PhoneProfile profile) {
        File[] slots = new File(base(c, profile), "systems").listFiles();
        if (slots == null) return null;
        java.util.Arrays.sort(slots, (a, b) -> b.getName().compareTo(a.getName()));
        for (File slot : slots) {
            if (slot.isDirectory() && validKey(slot.getName()) && installedAt(slot)) return slot.getName();
        }
        return null;
    }

    // ---- installing iOS 18.6.2 from a local IPSW, from the settings' main page ----

    static void pickLocalIpsw(Activity a, String build, String name) {
        PhoneProfile profile = PhoneProfiles.current(a);
        FirmwareRelease release = profile.release(build);
        if (release == null) return;
        pickingBuild = build;
        pickingName = name;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivityForResult(pick, PICK_IPSW);
        } catch (ActivityNotFoundException e) {
            pickingBuild = null;
            pickingName = null;
            Notices.show(a, R.string.ipa_no_picker);
        }
    }

    static void picked(SettingsActivity a, int request, int result, Intent data) {
        if (request != PICK_IPSW) return;
        String build = pickingBuild;
        String name = pickingName;
        pickingBuild = null;
        pickingName = null;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null || build == null) return;
        Uri uri = data.getData();
        if (DownloadService.running() || DownloadService.cleaning()) {
            Notices.show(a, R.string.settings_device_busy);
            return;
        }
        if (!beginInstall(a, build)) {
            Notices.show(a, R.string.settings_system_install_unavailable);
            return;
        }
        if (!Setup.slotStorageOk(a, true)) {
            cancelInstall(a, build);
            Notices.show(a, a.getString(R.string.settings_system_install_no_space,
                    Setup.bytes(Setup.slotStorageNeeded(a, true))));
            return;
        }
        if (!DownloadService.startLocal(a, uri)) {
            cancelInstall(a, build);
            Notices.show(a, R.string.firmware_service_failed);
            return;
        }
        Notices.show(a, a.getString(R.string.settings_system_install_started, name));
    }
}
