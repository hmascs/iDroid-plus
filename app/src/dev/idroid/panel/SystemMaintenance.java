// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;

/** One offline operation, owned by DownloadService even across activity recreation. */
final class SystemMaintenance {
    static final String ACTION = "dev.idroid.panel.MAINTENANCE";
    enum Task { UPDATE, EXPORT, IMPORT, VERIFY, UNDO, ROLLBACK, CLEAR_DATA, CLEAR_SYSTEM, CLEAR_TEMP }
    static volatile SystemMaintenance active;
    enum Status { SUCCESS, FAILED, PAUSED }

    static final class Outcome {
        final Device device;
        final String model;
        final Task task;
        final Status status;
        final String message;

        Outcome(Device device, String model, Task task, Status status, String message) {
            this.device = device;
            this.model = model;
            this.task = task;
            this.status = status;
            this.message = message;
        }
    }

    static volatile Outcome result;
    private static final java.util.Set<String> offered = new java.util.HashSet<>();
    final String model;
    final Device device;
    final Task task;
    final Uri document;
    final boolean metered;
    volatile String detail;
    volatile boolean downloading;
    volatile long bytes;
    private volatile boolean cancelled;
    private volatile Process helper;

    private SystemMaintenance(Context c, Device d, Task t, Uri uri, boolean anyNetwork) {
        device = d;
        model = d.model(c);
        task = t;
        document = uri;
        metered = anyNetwork;
    }

    static boolean newer(String current) {
        return current != null && current.matches("[0-9]+(\\.[0-9]+){1,3}")
                && UpdateVersion.compare(Device.PHONE.version, current) > 0;
    }

    // A cold launch offers the system before booting it. APK updates use a separate dialog.
    static boolean redirect(Activity a) {
        if (active == null) {
            if (Device.current(a) != Device.PHONE || DownloadService.running()
                    || !Intent.ACTION_MAIN.equals(a.getIntent().getAction())) return false;
            if (!offered.add(Device.PHONE.model(a))) return false;
            String version = Device.PHONE.installedVersion(a);
            if (version != null && !newer(version)) return false;
        }
        a.startActivity(new Intent(a, MaintenanceActivity.class).putExtra("launch", true));
        return true;
    }

    static void start(Context c, Device d, Task task, Uri uri, boolean anyNetwork) {
        if (DownloadService.running() || DownloadService.cleaning() || Installer.busy()
                || Device.current(c) != d || !d.installed(c)) {
            if (active == null)
                result = new Outcome(d, d.model(c), task, Status.FAILED, c.getString(R.string.settings_device_busy));
            return;
        }
        result = null;
        SystemMaintenance job = new SystemMaintenance(c, d, task, uri, anyNetwork);
        job.detail = c.getString(R.string.maintenance_check);
        active = job;
        try {
            if (c.startService(new Intent(c, DownloadService.class).setAction(ACTION)) == null)
                throw new IOException("DownloadService");
        } catch (IOException | RuntimeException e) {
            result = new Outcome(d, d.model(c), task, Status.FAILED, c.getString(R.string.maintenance_failure, e.getMessage()));
            active = null;
        }
    }

    void cancel() {
        cancelled = true;
        Process p = helper;
        if (p != null) p.destroyForcibly();
    }

    static String version(Context c, Device d) throws IOException, InterruptedException {
        String v = d.installedVersion(c), b = d.installedBuild(c);
        if (v != null && b != null) return v + " " + b;
        // Binary SystemVersion.plist on older installations.
        return new SystemMaintenance(c, d, null, null, false).command(c, "version");
    }

    private void transfer(InputStream input, OutputStream output) throws IOException {
        if (input == null || output == null) throw new IOException("Cannot open document");
        byte[] buffer = new byte[256 * 1024];
        for (int n; (n = input.read(buffer)) >= 0;) {
            if (cancelled) throw new IOException("Cancelled");
            output.write(buffer, 0, n);
            bytes += n;
        }
        output.flush();
    }

    private String command(Context c, String op) throws IOException, InterruptedException {
        File home = device.home(c);
        File log = File.createTempFile("maintenance-", ".log", c.getCacheDir());
        try {
            String tool = c.getApplicationInfo().nativeLibraryDir + "/libfwprep.so";
            Process p = helper = new ProcessBuilder(Pin.wrap(tool, "userdata", op, model))
                    .directory(home).redirectError(log).start();
            if (cancelled) throw new IOException("Cancelled");
            boolean reading = op.equals("import") || op.equals("verify");
            try (OutputStream stdin = p.getOutputStream()) {
                if (reading) {
                    try (InputStream input = c.getContentResolver().openInputStream(document)) {
                        transfer(input, stdin);
                    }
                }
            }
            String text = "";
            try (InputStream stdout = p.getInputStream()) {
                if (op.equals("export")) {
                    try (OutputStream out = c.getContentResolver().openOutputStream(document, "wt")) {
                        transfer(stdout, out);
                    }
                } else {
                    text = new BufferedReader(new InputStreamReader(stdout)).readLine();
                }
            }
            if (p.waitFor() != 0) {
                try (BufferedReader in = new BufferedReader(new FileReader(log))) {
                    String message = in.readLine();
                    throw new IOException(message == null ? "fwprep " + op : message);
                }
            }
            return text == null ? "" : text.trim();
        } finally {
            Process p = helper;
            if (p != null && p.isAlive()) {
                p.destroyForcibly();
                p.waitFor();
            }
            helper = null;
            log.delete();
        }
    }

    void run(DownloadService service, FirmwareDownload download) {
        try {
            Installer.between(() -> {
                perform(service, download);
                return null;
            });
            result = new Outcome(device, model, task, Status.SUCCESS, service.getString(R.string.maintenance_done));
        } catch (Exception e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            Log.w("iDroid", "Maintenance " + task, cause);
            String message = cancelled ? service.getString(R.string.firmware_paused)
                    : service.getString(R.string.maintenance_failure,
                            cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage());
            result = new Outcome(device, model, task, cancelled ? Status.PAUSED : Status.FAILED, message);
        }
    }

    private void perform(DownloadService service, FirmwareDownload download) throws Exception {
        File home = device.home(service);
        synchronized (Kernel.class) {
            if (Device.current(service) != device || !model.equals(device.model(service)) || !device.installed(service) || cancelled)
                throw new IOException(service.getString(R.string.settings_device_busy));
            if (task != Task.VERIFY) Kernel.stopForMaintenance(service, device);
        }
        String[] info = version(service, device).split(" ");
        if (info.length != 2 || !info[1].matches("[A-Za-z0-9]+")) throw new IOException("SystemVersion.plist");
        File data = new File(home, "data.previous-" + info[1]);
        File system = new File(home, "root.previous");
        detail = service.getString(R.string.maintenance_work);
        if (cancelled) throw new IOException("Cancelled");
        switch (task) {
            case UPDATE:
                // The gate is the release the update prepares, not always the latest: version
                // selection can pin an older build (a data import needs its exact build).
                if (device != Device.PHONE || system.exists()
                        || info[0] == null || !info[0].matches("[0-9]+(\\.[0-9]+){1,3}")
                        || UpdateVersion.compare(download.release.version, info[0]) <= 0)
                    throw new IOException(service.getString(R.string.maintenance_unavailable));
                long dataBytes = Long.parseLong(command(service, "size"));
                long required = Math.addExact(device.storageNeeded - download.have(), dataBytes);
                if (home.getUsableSpace() < required)
                    throw new IOException(service.getString(R.string.ipa_no_space, Setup.bytes(required),
                            Setup.bytes(home.getUsableSpace())));
                downloading = true;
                try {
                    if (!download.downloaded()) download.run();
                    if (cancelled || !download.downloaded())
                        throw new IOException(FirmwareDownload.status.error);
                } finally {
                    downloading = false;
                }
                service.installUpgrade(download, () -> command(service, "publish"));
                break;
            case CLEAR_DATA:
            case CLEAR_SYSTEM:
            case CLEAR_TEMP:
                File trash = FirmwareStaging.trash(home);
                if (!FirmwareInstall.deleteTree(trash)) throw new IOException(trash.getName());
                if (task == Task.CLEAR_TEMP) {
                    if (!FirmwareInstall.deleteTree(new File(home, "data.new"))) throw new IOException("data.new");
                    if (FirmwareStaging.exists(home)) FirmwareStaging.clear(home);
                } else {
                    FirmwareStaging.detach(home, task == Task.CLEAR_DATA ? data : system);
                    if (!FirmwareInstall.deleteTree(trash)) throw new IOException(trash.getName());
                }
                break;
            default:
                if (task == Task.IMPORT && data.exists())
                    throw new IOException(service.getString(R.string.maintenance_unavailable));
                command(service, task.name().toLowerCase(java.util.Locale.ROOT));
        }
    }
}
