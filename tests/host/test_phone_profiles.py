# SPDX-License-Identifier: GPL-3.0-or-later
"""Host coverage for the phone catalog and offline selection without Android or firmware."""

from pathlib import Path
import subprocess
import tempfile
import unittest


PANEL = Path(__file__).resolve().parents[2] / "app/src/dev/idroid/panel"

CONTEXT = """package android.content;
import java.io.File;
public class Context {
    private final File home;
    public Context(File home) { this.home = home; }
    public File getFilesDir() { return home; }
    public Context getApplicationContext() { return this; }
    public String getString(int id) { return "busy"; }
}
"""

TEST = """package dev.idroid.panel;
import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

class R { static class string { static int settings_device_busy = 1; } }
enum Device {
    PHONE, PAD;
    static Device selected = PHONE;
    static Device current(Context c) { return selected; }
}
class Kernel {
    static boolean booted, watch;
    static boolean running(Context c) { return booted; }
    static boolean companionRunning(Context c) { return watch; }
}
class WatchActivity {
    static boolean companion;
    static <T> T locked(Context c, Supplier<T> task) {
        if (!Thread.holdsLock(Kernel.class)) throw new AssertionError("unlocked");
        return task.get();
    }
}
class DownloadService {
    static int task;
    static boolean running() { return task == 1; }
    static boolean installing() { return task == 2; }
    static boolean cleaning() { return task == 3; }
}
class Installer { static boolean active; static boolean busy() { return active; } }
class SystemMaintenance { static Object active, result; }
class SystemDeletion { static boolean running; }
class GuestFiles {
    static File cancelled;
    static void cancelAppCryptexBackfill(File root) { cancelled = root; }
}
class PhoneSystems {
    static boolean installedIn(File base) {
        if (new File(base, "root/sbin/launchd").isFile()) return true;
        File[] slots = new File(base, "systems").listFiles();
        if (slots != null) for (File s : slots) if (new File(s, "root/sbin/launchd").isFile()) return true;
        return false;
    }
}
class AndroidFolder { static void stop(Device d) { assert d == Device.PHONE; } }
class FirmwareDownload { static int resets; static void resetStatus() { ++resets; } }
class FirmwareInstall {
    static FirmwareInstall status = new FirmwareInstall();
    enum Phase { IDLE, FAILED }
    Phase phase = Phase.FAILED;
    String error = "old";
    static boolean deleteTree(File f) { return true; }
}

public class TestPhones {
    static final PhoneProfile base = PhoneProfile.IPHONE_14, plus = PhoneProfile.IPHONE_14_PLUS;

    static void busy(Context c) throws IOException {
        try { PhoneProfiles.select(c, plus); throw new AssertionError("switched during operation"); }
        catch (IOException expected) { assert "busy".equals(expected.getMessage()); }
        assert PhoneProfiles.current(c) == base && FirmwareDownload.resets == 0;
    }

    public static void main(String[] args) throws Exception {
        Context c = new Context(new File(args[0]));
        Path files = c.getFilesDir().toPath();
        Path original = files.resolve("root/sbin/launchd");
        Path second = PhoneProfiles.home(c, plus).toPath().resolve("root/sbin/launchd");
        assert PhoneProfiles.home(c, base).equals(c.getFilesDir());
        assert !original.startsWith(second) && !second.startsWith(original);
        if (args[1].equals("restart")) {
            assert PhoneProfiles.current(c) == plus && PhoneProfiles.installed(c, plus);
            PhoneProfiles.select(c, base);
            assert PhoneProfiles.current(c) == base && Files.readAllBytes(original)[0] == 1;
            assert Files.readAllBytes(second)[0] == 2;
            return;
        }
        if (args[1].equals("unknown")) {
            assert PhoneProfiles.current(c) == base;
            assert PhoneProfile.forModel("../watch") == null;
            return;
        }
        assert PhoneProfiles.current(c) == base;
        Files.createDirectories(original.getParent());
        Files.write(original, new byte[] {1});
        assert PhoneProfiles.installed(c, base) && !PhoneProfiles.installed(c, plus);
        assert !Files.exists(PhoneProfiles.home(c, plus).toPath());
        assert base.key("pref").equals("pref") && !plus.key("pref").equals("pref");
        int supported = 0;
        for (PhoneProfile p : PhoneProfile.values()) {
            assert PhoneProfile.forModel(p.model) == p && p.release("24C100") == null;
            if (p.supported()) {
                ++supported;
                assert p.latest() == p.release("24C101") && p.release("24B156") != null;
                assert p.latest().ipswUrl.endsWith("/" + p.model + "_27.3.1_24C101_Restore.ipsw");
            } else {
                assert p.latest() == null && !PhoneProfiles.installed(c, p);
                try { PhoneProfiles.select(c, p); throw new AssertionError("unsupported phone"); }
                catch (IllegalArgumentException expected) { }
            }
        }
        assert supported == 6;
        FirmwareRelease ios18 = base.release("22G100"), plus18 = plus.release("22G100");
        assert ios18 != null && "18.6.2".equals(ios18.version);
        assert ios18.ipswUrl.endsWith("iPhone14,7_18.6.2_22G100_Restore.ipsw");
        assert plus18.ipswUrl.endsWith("iPhone14,8_18.6.2_22G100_Restore.ipsw");
        assert ios18.matches(0, 50882L, 0x797f3f58L) && ios18.matches(3, 6979321856L, 0x16b671daL);
        assert plus18.matches(0, 48772L, 0x39227137L) && plus18.matches(3, 6979321856L, 0xa97c9d14L);
        assert ios18.members[0].endsWith("/DeviceTree.d27ap.im4p");
        assert plus18.members[0].endsWith("/DeviceTree.d28ap.im4p");
        for (PhoneProfile p : PhoneProfile.values()) {
            FirmwareRelease r = p.release("22G100");
            assert r != null && r != p.latest() && p.latest() == p.release("24C101");
            assert r.version.equals("18.6.2") && r.ipswUrl.endsWith("/" + p.model + "_18.6.2_22G100_Restore.ipsw");
            assert r.members.length == 4 && r.deviceTree().startsWith("DeviceTree.");
        }
        assert PhoneProfile.IPHONE_13_PRO_MAX.release("22G100").matches(0, 48316L, 0x84b6d77eL);
        assert PhoneProfile.IPHONE_SE_3.release("22G100").matches(0, 47699L, 0x75def82dL);
        assert PhoneProfile.IPHONE_14_PRO.release("22G100").matches(0, 50066L, 0x15b445a4L);
        assert PhoneProfile.IPHONE_14_PRO_MAX.release("22G100").matches(0, 51590L, 0x8d11ddf3L);
        for (PhoneProfile p : new PhoneProfile[] {PhoneProfile.IPHONE_13_PRO_MAX,
                PhoneProfile.IPHONE_SE_3, PhoneProfile.IPHONE_14_PRO, PhoneProfile.IPHONE_14_PRO_MAX}) {
            assert p.release("24B156").ipswUrl.endsWith("/" + p.model + "_27.2.1_24B156_Restore.ipsw");
            assert p.latest().ipswUrl.endsWith("/" + p.model + "_27.3.1_24C101_Restore.ipsw");
        }
        assert PhoneProfiles.home(c, PhoneProfile.IPHONE_13_PRO_MAX).getName().equals("p143");
        assert PhoneProfiles.home(c, PhoneProfile.IPHONE_SE_3).getName().equals("p146");
        assert PhoneProfiles.home(c, PhoneProfile.IPHONE_14_PRO).getName().equals("p152");
        assert PhoneProfiles.home(c, PhoneProfile.IPHONE_14_PRO_MAX).getName().equals("p153");
        assert plus.release("24B156").matches(0, 49453L, 0xc3efb3ccL);
        assert plus.release("24C101").matches(0, 49454L, 0x30ce4d6eL);
        assert !plus.latest().matches(0, 49454L, 0xc3efb3ccL);
        assert !plus.latest().matches(0, 51588L, 0x01bce8f1L);
        assert plus.latest().members[0].endsWith("/DeviceTree.d28ap.im4p");
        FirmwareRelease ios18 = base.release("22G100"), plus18 = plus.release("22G100");
        assert ios18 != null && ios18.downloadable() && plus18 != null && plus18.downloadable();
        assert ios18.version.equals("18.6.2") && ios18.ipswUrl.endsWith("iPhone14,7_18.6.2_22G100_Restore.ipsw");
        assert plus18.ipswUrl.endsWith("iPhone14,8_18.6.2_22G100_Restore.ipsw");
        assert ios18.matches(0, 50882L, 0x797f3f58L) && ios18.matches(3, 6979321856L, 0x16b671daL);
        assert plus18.matches(0, 48772L, 0x39227137L) && plus18.matches(3, 6979321856L, 0xa97c9d14L);
        assert plus18.members[0].endsWith("/DeviceTree.d28ap.im4p");
        assert !plus18.matches(0, 50882L, 0x797f3f58L);
        assert ios18.downloadTotal() == 8665311145L && plus18.downloadTotal() == 8665309035L;
        for (int k = 1; k <= 3; ++k) { DownloadService.task = k; busy(c); }
        DownloadService.task = 0;
        Kernel.booted = true; busy(c); Kernel.booted = false;
        Kernel.watch = true; busy(c); Kernel.watch = false;
        WatchActivity.companion = true; busy(c); WatchActivity.companion = false;
        Installer.active = true; busy(c); Installer.active = false;
        SystemDeletion.running = true; busy(c); SystemDeletion.running = false;
        SystemMaintenance.active = c; busy(c); SystemMaintenance.active = null;
        Device.selected = Device.PAD; busy(c); Device.selected = Device.PHONE;
        Path blocker = Files.createDirectory(files.resolve("phone-model"));
        try { PhoneProfiles.select(c, plus); throw new AssertionError("ignored storage failure"); }
        catch (IOException expected) { assert PhoneProfiles.current(c) == base; }
        Files.delete(blocker);
        PhoneProfiles.select(c, plus);
        PhoneProfiles.select(c, plus);
        assert PhoneProfiles.current(c) == plus && FirmwareDownload.resets == 1;
        assert GuestFiles.cancelled.equals(files.resolve("root").toFile());
        assert FirmwareInstall.status.phase == FirmwareInstall.Phase.IDLE && FirmwareInstall.status.error == null;
        Files.createDirectories(second.getParent());
        Files.write(second, new byte[] {2});
        assert PhoneProfiles.installed(c, plus) && Files.readAllBytes(original)[0] == 1;
    }
}
"""


class PhoneProfilesTest(unittest.TestCase):
    def test_selection_and_restart(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            files = root / "files"
            files.mkdir()
            (root / "Context.java").write_text(CONTEXT, encoding="utf-8")
            (root / "TestPhones.java").write_text(TEST, encoding="utf-8")
            sources = [PANEL / (name + ".java") for name in ("PhoneProfile", "PhoneProfiles", "FirmwareRelease")]
            subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", root, *sources,
                            root / "Context.java", root / "TestPhones.java"], check=True, timeout=30)
            for step in ("select", "restart", "unknown"):
                if step == "unknown":
                    (files / "phone-model").write_text("../watch", encoding="utf-8")
                subprocess.run(["java", "-ea", "-cp", root, "dev.idroid.panel.TestPhones", files, step],
                               check=True, timeout=15)
