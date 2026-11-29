package vn.karaoke.youtube;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * v1.0.42: status callback for PackageInstaller session installs.
 * UpdateChecker commits a session; the SYSTEM sends
 * STATUS_PENDING_USER_ACTION (with the install-confirmation intent),
 * STATUS_SUCCESS and STATUS_FAILURE to this receiver.
 *
 * v1.0.45 — WHY v1.0.42 NEVER INSTALLED (root cause, code evidence):
 * UpdateChecker committed the session with a FLAG_IMMUTABLE status
 * PendingIntent. The system delivers the session status by FILLING IN
 * the extras (EXTRA_STATUS / EXTRA_STATUS_MESSAGE / EXTRA_INTENT) —
 * an immutable PendingIntent silently drops the fill-in, so this
 * receiver always saw status -1 with no extras: the "default:" branch
 * logged "session status -1" and did nothing. Session committed, state
 * stayed "ready", no confirm screen, no error, and the next 1-min poll
 * committed yet another dead session — for 35+ minutes. The log token
 * was full at the time, so nobody saw it. The fix is in UpdateChecker
 * (mutable status PendingIntent). This class now also:
 * (a) records EVERY status into SharedPreferences
 * (UpdateChecker.recordStep) so GET /api/update/status tells the
 * truth even when the log channel is dead — no more silent "ready";
 * (b) logs the FULL confirm intent on rejection (component + action),
 * not just the package name;
 * (c) starts the confirm intent THREE ways, because a background
 * receiver's startActivity can be silently dropped by the Android 10+
 * background-activity-start restriction: (1) direct startActivity
 * (works when the app is in the foreground), (2) a full-screen-intent
 * notification when the app is NOT in the foreground (full-screen
 * intents are exempt from that restriction), (3) the intent is
 * persisted (UpdateChecker.setConfirmPending) and
 * KaraokeActivity.onResume starts it from the foreground — the last
 * resort that can never be blocked;
 * (d) never leaves a stale confirm behind: terminal outcomes clear
 * the pending flag, and the activity retry refuses a version this
 * build already has or a stale (10+ min) intent.
 * v1.0.48: (1) was a lie — startActivity() does NOT throw when
 * Android silently drops the start, so the code recorded
 * "confirm-started" while no installer screen ever appeared (the
 * v1.0.47 install sat wedged exactly like this). The receiver now
 * verifies ~2 s later whether the installer is really in the
 * foreground and posts the full-screen notification when it is not
 * (skipped when the install already finished). Paths (1)-(3) and
 * the pending flag are otherwise untouched.
 * Only the package name of the confirmation intent's target is ever
 * logged — never any window content.
 */
public class InstallStatusReceiver extends BroadcastReceiver {
    public static final String ACTION = "vn.karaoke.youtube.action.INSTALL_STATUS";
    private static final String CHANNEL_UPDATE = "karaoke_update";
    private static final int NOTIF_UPDATE_ID = 8794;

    @Override public void onReceive(Context context, Intent intent) {
        try {
            if (intent == null || !ACTION.equals(intent.getAction())) return;
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            switch (status) {
                case PackageInstaller.STATUS_PENDING_USER_ACTION: {
                    Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm == null) {
                        StartupLog.log("Cap nhat: session doi xac nhan nhung khong co intent");
                        UpdateChecker.recordStep(context, "error",
                                "session doi xac nhan nhung khong co intent");
                        AutoInstallService.setPendingUpdate(false);
                        UpdateChecker.clearConfirmPending(context);
                        return;
                    }
                    // Only start the confirmation if it really targets a
                    // system installer — a spoofed broadcast must not make
                    // us launch an arbitrary activity.
                    String targetPkg = confirm.getPackage();
                    if (targetPkg == null && confirm.getComponent() != null) {
                        targetPkg = confirm.getComponent().getPackageName();
                    }
                    if (targetPkg == null
                            || !(targetPkg.contains("packageinstaller")
                            || targetPkg.contains("installer"))) {
                        StartupLog.log("Cap nhat: intent xac nhan la (bo qua): pkg=" + targetPkg
                                + " component=" + confirm.getComponent()
                                + " action=" + confirm.getAction());
                        UpdateChecker.recordStep(context, "error",
                                "confirm intent bi tu choi: " + targetPkg);
                        AutoInstallService.setPendingUpdate(false);
                        UpdateChecker.clearConfirmPending(context);
                        return;
                    }
                    // Persist the confirm intent FIRST: if the direct
                    // start below is silently dropped (background
                    // activity start, API 30) the foreground activity
                    // retries it on its next onResume.
                    int code = UpdateChecker.pendingInstallCode(context);
                    // v1.0.54: say NOW whether the auto-install
                    // service is actually enabled — if it is not,
                    // the installer will sit at "Cài đặt" until
                    // the user taps it by hand.
                    StartupLog.log("Cap nhat: AutoInstall "
                            + (AutoInstallService.isEnabled(context)
                                    ? "dang bat"
                                    : "CHUA bat — can bat trong Cai dat > Tro nang (Karaoke Auto-Install)"));
                    UpdateChecker.setConfirmPending(context, code,
                            confirm.toUri(Intent.URI_INTENT_SCHEME));
                    UpdateChecker.recordStep(context, "confirm-waiting", "");
                    StartupLog.log("Cap nhat: mo man hinh xac nhan cai dat (" + targetPkg + ")");
                    boolean foreground = isAppForeground(context);
                    boolean started = false;
                    try {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(confirm);
                        started = true;
                        UpdateChecker.recordStep(context, "confirm-started", "");
                        StartupLog.log("Cap nhat: da mo man hinh xac nhan");
                    } catch (Throwable t) {
                        UpdateChecker.recordStep(context, "confirm-failed",
                                "mo man hinh xac nhan LOI: " + t);
                        StartupLog.log("Cap nhat: mo man hinh xac nhan LOI: " + t);
                    }
                    // The direct start above is silently dropped (no
                    // exception) when the app is not in the foreground,
                    // so when background, ALSO post a full-screen-intent
                    // notification — full-screen intents are exempt from
                    // the background-activity-start restriction. When
                    // the app IS in the foreground the direct start
                    // already worked and no notification is needed.
                    // The pending flag stays set either way until a
                    // terminal status arrives, so the activity retry
                    // and the 1-min dedup both keep working.
                    if (!started && !foreground) {
                        postConfirmNotification(context, confirm);
                    }
                    // v1.0.48: startActivity() does NOT throw when
                    // Android silently drops the start — started==true
                    // is a LIE in that case (proven live 2026-11-29:
                    // v1.0.47 sat "confirm-started" with no installer
                    // screen on the TV and the pending flag blocking
                    // every later promptInstall). Verify ~2 s later
                    // whether the installer activity REALLY came to
                    // the foreground; if it did not (and the confirm
                    // is still pending — i.e. the install did not
                    // already finish), post the full-screen
                    // notification, the BAL-exempt path the user can
                    // tap. The pending-flag / onResume retry logic
                    // is untouched — this only makes path (1) honest.
                    final Context appCtx = context.getApplicationContext();
                    final Intent confirmFinal = confirm;
                    final String targetPkgFinal = targetPkg;
                    final int codeFinal = code;
                    new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override public void run() {
                            try {
                                if (!UpdateChecker.isConfirmPendingFresh(appCtx, codeFinal)) return;
                                if (isPackageForeground(appCtx, targetPkgFinal)) {
                                    StartupLog.log("Cap nhat: man hinh xac nhan da mo");
                                    return;
                                }
                                StartupLog.log("Cap nhat: man hinh xac nhan chua mo sau 2s — gui thong bao");
                                postConfirmNotification(appCtx, confirmFinal);
                            } catch (Throwable ignored) { }
                        }
                    }, 2000);
                    break;
                }
                case PackageInstaller.STATUS_SUCCESS:
                    StartupLog.log("Cap nhat: cai xong (session)");
                    UpdateChecker.recordStep(context, "installed", "");
                    AutoInstallService.setPendingUpdate(false);
                    UpdateChecker.clearConfirmPending(context);
                    break;
                case PackageInstaller.STATUS_FAILURE:
                case PackageInstaller.STATUS_FAILURE_ABORTED:
                case PackageInstaller.STATUS_FAILURE_BLOCKED:
                case PackageInstaller.STATUS_FAILURE_CONFLICT:
                case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                case PackageInstaller.STATUS_FAILURE_INVALID:
                case PackageInstaller.STATUS_FAILURE_STORAGE:
                    StartupLog.log("Cap nhat: session LOI " + status
                            + (msg == null ? "" : ": " + msg));
                    UpdateChecker.recordStep(context, "error",
                            "session LOI " + status + (msg == null ? "" : ": " + msg));
                    AutoInstallService.setPendingUpdate(false);
                    UpdateChecker.clearConfirmPending(context);
                    break;
                default:
                    // -1 (no extras at all) means the status PendingIntent
                    // dropped the system's fill-in — on v1.0.42 that was
                    // the FLAG_IMMUTABLE bug (see UpdateChecker); if it
                    // ever happens again, say so plainly instead of
                    // silently doing nothing.
                    StartupLog.log("Cap nhat: session status " + status
                            + (msg == null ? "" : ": " + msg));
                    UpdateChecker.recordStep(context, "status-" + status,
                            status == -1
                                    ? "session status -1 (khong co extra — PendingIntent co the bi immutable)"
                                    : "session status " + status + (msg == null ? "" : ": " + msg));
                    if (status == -1) {
                        AutoInstallService.setPendingUpdate(false);
                        UpdateChecker.clearConfirmPending(context);
                    }
                    break;
            }
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: receiver LOI: " + t);
            try { UpdateChecker.recordStep(context, "error", "receiver LOI: " + t); } catch (Exception ignored) { }
        }
    }

    /** True when our process currently has a visible / foreground state
     * (an activity in the foreground counts; a bare foreground service
     * does not make a receiver's startActivity safe). */
    private static boolean isAppForeground(Context context) {
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                if (p == null || p.processName == null) continue;
                if (p.processName.equals(context.getPackageName())) {
                    return p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                            || p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** v1.0.48: true when the given package currently owns a
     * FOREGROUND process (its activity is on top). Used to verify
     * the installer really opened after the confirm start — a
     * merely VISIBLE process does not count. */
    private static boolean isPackageForeground(Context context, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                if (p == null || p.processName == null) continue;
                if (p.processName.equals(pkg) || p.processName.startsWith(pkg + ":")) {
                    return p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** Full-screen-intent notification carrying the install-confirm
     * intent — the BAL-exempt path when the app is in the background.
     * The PendingIntent here is an ACTIVITY intent that needs no
     * fill-in, so FLAG_IMMUTABLE is correct for it (unlike the
     * PackageInstaller status PendingIntent). */
    private static void postConfirmNotification(Context context, Intent confirm) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_UPDATE, "Karaoke — cập nhật",
                        NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            PendingIntent full = PendingIntent.getActivity(context, 4, confirm,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(context, CHANNEL_UPDATE);
            else b = new Notification.Builder(context);
            Notification n = b.setContentTitle("Karaoke YouTube")
                    .setContentText("Có bản Karaoke mới — chạm để cài đặt")
                    .setSmallIcon(R.drawable.ic_app)
                    .setContentIntent(full)
                    .setFullScreenIntent(full, true)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_UPDATE_ID, n);
            StartupLog.log("Cap nhat: da gui thong bao full-screen cho man hinh xac nhan");
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: gui thong bao xac nhan LOI: " + t);
        }
    }
}
