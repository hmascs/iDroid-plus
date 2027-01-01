// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.net.Uri;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.io.IOException;

/**
 * The firmware's download (FirmwareDownload) and then its install (FirmwareInstall), in the
 * foreground with a notification, so that they go on while the user is elsewhere and the
 * screen is off: they take a while.
 */
public final class DownloadService extends Service {
    static final String START = "dev.idroid.panel.download.START", PAUSE = "dev.idroid.panel.download.PAUSE";
    private static final String CLEAN = "dev.idroid.panel.download.CLEAN", ANY_NETWORK = "anyNetwork";
    private static final String CHANNEL = "download";
    private static final int NOTIFICATION = 1;

    private static volatile FirmwareDownload running;  // main thread; also while the install runs
    private static volatile FirmwareInstall installing;
    private static volatile boolean localRun;
    private static volatile boolean cancelled;
    private static volatile boolean cleaning;
    // A request sent from the guide, before onStartCommand has been dispatched.
    private static volatile long cleanupRequestedUntil;
    static boolean cleaning() {
        return cleaning || android.os.SystemClock.uptimeMillis() < cleanupRequestedUntil;
    }
    static void clean(Context c, Device device) {
        if (running != null || cleaning()) return;
        cleanupRequestedUntil = android.os.SystemClock.uptimeMillis() + 2000;
        try {
            if (c.startService(new Intent(c, DownloadService.class).setAction(CLEAN)
                    .putExtra("model", device.model(c))) != null) return;
        } catch (RuntimeException e) {
            Log.w("iDroid", "Could not request unfinished install cleanup", e);
        }
        cleanupRequestedUntil = 0;
        Notices.show(c, R.string.staging_failed);
    }
    static boolean localRunning() { return localRun; }
    // Started from the guide on screen, so a plain start is allowed; the service then puts itself
    // in the foreground, and a phone that refuses that leaves no foreground owed (see onStartCommand).
    static boolean startLocal(Context c, Uri uri) {
        return request(c, new Intent(c, DownloadService.class).setAction(START).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean addingSystem;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    /** @param anyNetwork the user was told that the network is metered, and goes on (FirmwareDownload) */
    static boolean start(Context c, boolean anyNetwork) {
        return request(c, new Intent(c, DownloadService.class).setAction(START).putExtra(ANY_NETWORK, anyNetwork));
    }

    private static volatile long requestedUntil;

    private static boolean request(Context c, Intent intent) {
        if (running() || cleaning()) return false;
        Device device = Device.current(c);
        FirmwareRelease release = device.downloadFirmware(c);
        // An installed phone may still add another system (PhoneSystems.pendingInstall): its
        // release is the pending build and its home the new slot. iOS 18 can download from
        // Apple or install from a locally picked IPSW.
        boolean localPick = intent.getData() != null;
        if (!localPick && !release.downloadable()) return false;
        if (device.installed(c) && !(device.iphone() && PhoneSystems.pendingInstall(c) != null)) return false;
        intent.putExtra("model", device.model(c)).putExtra("build", release.build);
        requestedUntil = android.os.SystemClock.uptimeMillis() + 2000;
        try {
            if (c.startService(intent) != null) return true;
        } catch (RuntimeException e) {
            Log.w("iDroid", "Could not start firmware service", e);
        }
        requestedUntil = 0;
        FirmwareDownload.status.error = c.getString(R.string.firmware_service_failed);
        FirmwareDownload.status.noSpace = false;
        FirmwareDownload.status.phase = FirmwareDownload.Phase.FAILED;
        return false;
    }

    static void pause(Context c) {
        c.startService(new Intent(c, DownloadService.class).setAction(PAUSE));
    }

    static boolean running() {
        return running != null || SystemMaintenance.active != null
                || android.os.SystemClock.uptimeMillis() < requestedUntil
                || PhoneSystems.discarding();
    }

    static boolean installing() {
        return installing != null;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLanguage.wrap(base));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        final SystemMaintenance job = SystemMaintenance.active;
        if (SystemMaintenance.ACTION.equals(action) && job == null) {
            if (running == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (PAUSE.equals(action)) {
            if (job != null && !job.downloading) return START_NOT_STICKY;
            if (job != null) job.cancel();
            if (cleaning) return START_NOT_STICKY;
            if (localRun) { cancelled = true; if (installing != null) installing.stop(); return START_NOT_STICKY; }
            if (installing != null) return START_NOT_STICKY;  // it would start over: it goes on
            if (running != null) running.stop();
            else stopSelf();
            return START_NOT_STICKY;
        }
        if (job != null && !SystemMaintenance.ACTION.equals(action)) return START_NOT_STICKY;
        final Uri local = intent == null ? null : intent.getData();
        final boolean cleanup = CLEAN.equals(action);
        if (cleanup) cleanupRequestedUntil = 0;
        if (running != null) return START_NOT_STICKY;
        final Device device = job == null ? Device.current(this) : job.device;
        // The update task downloads what version selection chose (Device.downloadFirmware);
        // the other maintenance tasks never download, and a first install keeps its own choice.
        final FirmwareRelease release = job == null || job.task == SystemMaintenance.Task.UPDATE
                ? device.downloadFirmware(this) : device.latestFirmware(this);
        if (START.equals(action)) {
            requestedUntil = 0;
            boolean adding = device.iphone() && PhoneSystems.pendingInstall(this) != null;
            addingSystem = adding;
            if ((device.installed(this) && !adding) || !device.model(this).equals(intent.getStringExtra("model"))
                    || !release.build.equals(intent.getStringExtra("build"))) {
                addingSystem = false;
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        } else if (!cleanup && job == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        // The first foreground notification is built before the worker starts.
        if (running == null) {
            cleaning = cleanup;
            localRun = !cleanup && local != null;
        }
        try {
            // Name the manifest's type: some Android 17 phones take a foreground service started
            // without one as of type "none" and refuse it (InvalidForegroundServiceTypeException).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else
                startForeground(NOTIFICATION, notification());
        } catch (RuntimeException e) {
            // Refused all the same: rather than the app ending, the work goes on as a plain
            // service, so best with iDroid open.
            Log.w("iDroid", "firmware download: not let into the foreground", e);
        }
        final FirmwareDownload d = new FirmwareDownload(this, device, release,
                job != null ? job.metered : intent != null && intent.getBooleanExtra(ANY_NETWORK, false));
        running = d;
        cancelled = false;
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iDroid:download");
        wake.acquire();
        wifi = getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "iDroid:download");
        if (local == null && !cleanup && (job == null || job.task == SystemMaintenance.Task.UPDATE)) wifi.acquire();
        new Thread(() -> {
            try {
                if (job != null) {
                    job.run(this, d);
                } else if (cleanup) {
                    int notice = clearStaging(intent.getStringExtra("model"));
                    main.post(() -> Notices.show(this, notice));
                } else if (local != null) {
                    installing = new FirmwareInstall(this, d.device, d.release, local);
                    if (!cancelled && canInstall(d.device)) installing.run();
                } else {
                    if (!d.downloaded()) d.run();
                    else FirmwareDownload.status.phase = FirmwareDownload.Phase.DONE;
                    if (!cancelled && FirmwareDownload.status.phase == FirmwareDownload.Phase.DONE && canInstall(d.device)) {
                        installing = new FirmwareInstall(this, d.device, d.release, null);
                        if (!cancelled) installing.run();
                    }
                }
            } finally {
                main.post(() -> {
                    main.removeCallbacks(update);
                    running = null;
                    if (job != null) SystemMaintenance.active = null;
                    installing = null;
                    localRun = false;
                    addingSystem = false;
                    cleaning = false;
                    if (wake.isHeld()) wake.release();
                    if (wifi.isHeld()) wifi.release();
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    // Refused the foreground, the progress was a plain notification: remove it too.
                    getSystemService(NotificationManager.class).cancel(NOTIFICATION);
                    stopSelf();
                });
            }
        }, "firmware download").start();
        if (!cleanup) main.postDelayed(update, 1000);
        return START_NOT_STICKY;
    }

    /** Whether the selected release still needs installing: a first install, or a new slot being added. */
    private boolean canInstall(Device device) {
        return !device.installed(this)
                || (device.iphone() && PhoneSystems.pendingInstall(this) != null
                    && !PhoneSystems.installedAtKey(this, PhoneSystems.pendingInstall(this)));
    }

    void installUpgrade(FirmwareDownload download, FirmwareInstall.Upgrade publish) throws IOException {
        installing = new FirmwareInstall(this, download.device, download.release, null);
        if (cancelled || !installing.run(publish)) throw new IOException(FirmwareInstall.status.error);
    }

    // Android 15+ limits background dataSync time. End the service promptly;
    // the worker retains completed download chunks and releases its locks in finally.
    @Override
    public void onTimeout(int startId, int fgsType) {
        cancelled = true;
        SystemMaintenance job = SystemMaintenance.active;
        if (job != null) job.cancel();
        FirmwareDownload download = running;
        FirmwareInstall install = installing;
        main.removeCallbacks(update);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (install != null) install.stop();
        if (download != null) download.stop();
    }

    // 清理和安装共用服务的任务槽。确认后设备可能已改变，须在切换锁内重新核对。
    private int clearStaging(String model) {
        synchronized (Kernel.class) {
            Device device = Device.current(this);
            if (!device.model(this).equals(model) || Kernel.hasFirmware(this)) return R.string.staging_changed;
            try {
                FirmwareStaging.clear(device.home(this));
                return R.string.staging_cleared;
            } catch (IOException | RuntimeException e) {
                Log.w("iDroid", "Could not clean unfinished install", e);
                return R.string.staging_failed;
            }
        }
    }
    private final Runnable update = new Runnable() {
        @Override
        public void run() {
            if (running == null) return;
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
            main.postDelayed(this, 1000);
        }
    };

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW));
        FirmwareDownload.Status s = FirmwareDownload.status;
        boolean install = installing != null;
        String text;
        int permille;
        SystemMaintenance job = SystemMaintenance.active;
        if (job != null && !job.downloading && !install) {
            text = job.detail;
            if (job.bytes > 0) text += " · " + Setup.bytes(job.bytes);
            permille = 0;
        } else if (cleaning) {
            text = getString(R.string.staging_working);
            permille = 0;
        } else if (install) {
            FirmwareInstall.Status i = FirmwareInstall.status;
            permille = (int) (i.done * 1000 / FirmwareInstall.total());
            text = FirmwareInstall.stepText(this, FirmwareInstall.status.step) + " · " + permille / 10 + " % · " + FirmwareInstall.progressDetail(this);
        } else if (localRun) {
            permille = 0;
            text = Device.current(this).words(getString(R.string.local_install)).toString();
        } else {
            permille = (int) (s.done * 1000 / FirmwareDownload.total(this));
            if (s.phase == FirmwareDownload.Phase.WAITING && s.metered) text = Setup.waitingForWifi(this);
            else text = getString(R.string.firmware_progress, Setup.bytes(s.done), Setup.bytes(FirmwareDownload.total(this)));
            if (s.phase == FirmwareDownload.Phase.DOWNLOADING && s.speed > 0)
                text += " · " + getString(R.string.firmware_speed, Setup.bytes((long) s.speed),
                        Setup.duration(this, (long) ((FirmwareDownload.total(this) - s.done) / s.speed)));
        }
        // A download that adds a system beside an installed phone returns to Settings, where its
        // progress and retry/cancel live; a first installation returns to the guide.
        boolean adding = addingSystem && Device.current(this).installed(this);
        Class<?> screen = job != null ? MaintenanceActivity.class
                : adding ? SettingsActivity.class : SetupActivity.class;
        PendingIntent open = PendingIntent.getActivity(this, job == null ? 0 : 2,
                new Intent(this, screen).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause = PendingIntent.getService(this, 1,
                new Intent(this, DownloadService.class).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(job != null ? getString(R.string.maintenance_title) : Device.current(this).words(getString(cleaning ? R.string.firmware_title
                        : install || localRun ? R.string.notification_title_install : R.string.notification_title)))
                .setContentText(text)
                .setProgress(1000, permille, cleaning || (job != null && !job.downloading && !install))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open);
        if (!cleaning && (job == null || job.downloading) && (!install || localRun))
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_launcher_monochrome),
                    getString(localRun ? R.string.local_cancel : R.string.firmware_pause), pause).build());
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
