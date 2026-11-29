package vn.karaoke.youtube;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/**
 * v1.0.42: status callback for PackageInstaller session installs.
 * UpdateChecker commits a session; the SYSTEM (not our app) then opens
 * the install-confirmation screen via STATUS_PENDING_USER_ACTION, so a
 * background activity start can no longer be silently dropped — that is
 * exactly what killed v1.0.40: log "mo man hinh cai dat" with no
 * installer window ever appearing and no "AutoInstall:" line at all.
 * Only the package name of the confirmation intent's target is ever
 * logged — never any window content.
 */
public class InstallStatusReceiver extends BroadcastReceiver {
    public static final String ACTION = "vn.karaoke.youtube.action.INSTALL_STATUS";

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
                        AutoInstallService.setPendingUpdate(false);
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
                        StartupLog.log("Cap nhat: intent xac nhan la (bo qua): " + targetPkg);
                        AutoInstallService.setPendingUpdate(false);
                        return;
                    }
                    StartupLog.log("Cap nhat: mo man hinh xac nhan cai dat (" + targetPkg + ")");
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                    break;
                }
                case PackageInstaller.STATUS_SUCCESS:
                    StartupLog.log("Cap nhat: cai xong (session)");
                    AutoInstallService.setPendingUpdate(false);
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
                    AutoInstallService.setPendingUpdate(false);
                    break;
                default:
                    StartupLog.log("Cap nhat: session status " + status);
                    break;
            }
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: receiver LOI: " + t);
        }
    }
}
