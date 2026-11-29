package vn.karaoke.youtube;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;

/**
 * v1.0.40: AUTO-INSTALL (no root, no device owner — the legitimate way).
 * The user is tired of every update stopping at the system install screen
 * ("Cài đặt" tap by hand). A fully SILENT install is impossible for a
 * normal app on a stock, unrooted box (only system apps / device owner
 * can install without the user). What this service does: once the user
 * enables it ONCE in TV Settings -> Accessibility ("Karaoke Auto-Install"),
 * it watches ONLY the system package installer window and taps the
 * Install button for him, then taps Open on the finished screen.
 * The install screen may still flash briefly — that is the honest limit;
 * true silent install would need device-owner/root, which this box does
 * not have (see README v1.0.40).
 *
 * v1.0.42: PENDING-UPDATE WINDOW LOGGING + WIDER INSTALLER MATCH.
 * v1.0.40 failed silently on this box: the installer window never
 * appeared, so the service saw nothing and logged nothing after
 * "AutoInstall: service da bat" — there was no way to know whether
 * the installer package on this box is one of the two known ones.
 * While an update install is pending (UpdateChecker sets the flag when
 * it commits a session; InstallStatusReceiver clears it on success /
 * failure), the service now logs the PACKAGE NAME of every foreground
 * window change ("AutoInstall: thay cua so <package>") — package name
 * ONLY, never window contents — and also tries the Install / Open
 * buttons in ANY package whose name contains "packageinstaller" or
 * "installer", not just the two known ones. To receive those events the
 * packageNames restriction was removed from the service config: the
 * service now technically receives window events from all apps, but it
 * still ONLY ever CLICKS inside installer packages and ONLY logs
 * package names. Pending expires after 5 min so the logging stops.
 *
 * SAFETY (hard rules, do not relax):
 * - The service ONLY clicks Install ("Cài đặt"/"Install") and Open
 *   ("Mở"/"Open") buttons, and only inside a package whose name is a
 *   known installer or contains "packageinstaller"/"installer".
 * - It NEVER logs window contents: the only log lines are
 *   "AutoInstall: ..." (service on/off, window package seen, button
 *   clicked / not found). No node text is ever written to any log.
 * - OFF by default: an AccessibilityService is disabled until the user
 *   enables it in Settings; the app never enables it by itself.
 */
public class AutoInstallService extends AccessibilityService {
    private static final String PKG_AOSP = "com.android.packageinstaller";
    private static final String PKG_GOOGLE = "com.google.android.packageinstaller";
    /** AOSP installer "OK" button id (pre-Android 12); the generic
     * android:id/button1 is the positive button on newer installers. */
    private static final String ID_OK_AOSP = "com.android.packageinstaller:id/ok_button";
    private static final String ID_OK_GOOGLE = "com.google.android.packageinstaller:id/ok_button";
    private static final String ID_BUTTON1 = "android:id/button1";
    private static final String[] TEXT_INSTALL = {"Cài đặt", "Install"};
    private static final String[] TEXT_OPEN = {"Mở", "Open"};
    /** One click per button label per 3 s — the installer fires several
     * content-changed events per screen; without this the same button
     * would be clicked many times (harmless but noisy in the log). */
    private static final long DEBOUNCE_MS = 3000;
    private long lastClickMs = 0;
    private String lastClicked = "";

    /** v1.0.42: true while an update install is in flight (set by
     * UpdateChecker when it commits a session, cleared by
     * InstallStatusReceiver on success/failure and by the service
     * itself when it taps Open or after PENDING_TIMEOUT_MS). While set,
     * foreground window packages are logged (name only) and
     * installer-like packages are also tried. */
    private static volatile boolean pendingUpdate = false;
    private static volatile long pendingSinceMs = 0;
    private static final long PENDING_TIMEOUT_MS = 5L * 60 * 1000; // 5 min
    private static String lastLoggedPkg = null;
    private static long lastLoggedPkgMs = 0;

    public static void setPendingUpdate(boolean on) {
        pendingUpdate = on;
        pendingSinceMs = on ? System.currentTimeMillis() : 0;
        lastLoggedPkg = null;
        lastLoggedPkgMs = 0;
    }

    @Override public void onServiceConnected() {
        StartupLog.log("AutoInstall: service da bat");
    }

    @Override public void onInterrupt() {
        StartupLog.log("AutoInstall: interrupt");
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            if (event == null) return;
            int type = event.getEventType();
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
            CharSequence pkg = event.getPackageName();
            if (pkg == null) return;
            String p = pkg.toString();
            boolean knownInstaller = PKG_AOSP.equals(p) || PKG_GOOGLE.equals(p);
            String lower = p.toLowerCase(java.util.Locale.US);
            boolean installerLike = lower.contains("packageinstaller") || lower.contains("installer");
            // v1.0.42: while an update install is pending, log the
            // foreground window's package name (name ONLY) on window
            // changes so the next diagnosis knows exactly which
            // installer this box uses. Pending expires after 5 min.
            if (pendingUpdate) {
                if (System.currentTimeMillis() - pendingSinceMs > PENDING_TIMEOUT_MS) {
                    pendingUpdate = false;
                } else if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    logWindowPackage(p);
                }
            }
            // ONLY installer packages — never any other app.
            if (!knownInstaller && !(pendingUpdate && installerLike)) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            try {
                // Install first (by id, then by text), then Open on the
                // finished screen. One click per event at most.
                if (clickById(root, ID_OK_AOSP, "cai dat")) return;
                if (clickById(root, ID_OK_GOOGLE, "cai dat")) return;
                if (clickById(root, ID_BUTTON1, "cai dat")) return;
                if (clickByText(root, TEXT_INSTALL, "cai dat")) return;
                if (clickByText(root, TEXT_OPEN, "mo")) return;
            } finally {
                try { root.recycle(); } catch (Exception ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    /** Log a foreground window's package name (name ONLY, deduped: same
     * package again within 10 s is not logged twice). */
    private void logWindowPackage(String p) {
        long now = System.currentTimeMillis();
        if (p.equals(lastLoggedPkg) && now - lastLoggedPkgMs < 10000) return;
        lastLoggedPkg = p;
        lastLoggedPkgMs = now;
        StartupLog.log("AutoInstall: thay cua so " + p);
    }

    private boolean clickById(AccessibilityNodeInfo root, String viewId, String label) {
        try {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes == null) return false;
            for (AccessibilityNodeInfo n : nodes) {
                try {
                    if (n != null && n.isEnabled() && tryClick(n, label)) return true;
                } finally {
                    try { if (n != null) n.recycle(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Walk the tree for a clickable button whose text matches one of
     * the targets (exact match, case-insensitive). If the matching node
     * itself is not clickable, try its clickable parent. */
    private boolean clickByText(AccessibilityNodeInfo root, String[] targets, String label) {
        try {
            return clickByTextWalk(root, targets, label);
        } catch (Exception ignored) { return false; }
    }

    private boolean clickByTextWalk(AccessibilityNodeInfo node, String[] targets, String label) {
        if (node == null) return false;
        CharSequence t = node.getText();
        if (t != null) {
            String s = t.toString().trim();
            for (String want : targets) {
                if (want.equalsIgnoreCase(s)) {
                    if (tryClick(node, label)) return true;
                    AccessibilityNodeInfo parent = node.getParent();
                    if (parent != null) {
                        try {
                            if (tryClick(parent, label)) return true;
                        } finally {
                            try { parent.recycle(); } catch (Exception ignored) { }
                        }
                    }
                    return false;
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                if (clickByTextWalk(child, targets, label)) return true;
            } finally {
                try { child.recycle(); } catch (Exception ignored) { }
            }
        }
        return false;
    }

    /** Click a node if it is clickable (or its parent is) — debounced
     * per label so one screen never logs/clicks twice. On a successful
     * Open tap the install is done, so the pending-update flag clears. */
    private boolean tryClick(AccessibilityNodeInfo node, String label) {
        try {
            long now = System.currentTimeMillis();
            if (label.equals(lastClicked) && now - lastClickMs < DEBOUNCE_MS) return false;
            AccessibilityNodeInfo target = node;
            if (!node.isClickable()) {
                AccessibilityNodeInfo parent = node.getParent();
                if (parent == null || !parent.isClickable()) return false;
                target = parent;
            }
            if (!target.isEnabled()) return false;
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                lastClicked = label;
                lastClickMs = now;
                if ("cai dat".equals(label)) {
                    StartupLog.log("AutoInstall: da bam Cai dat");
                } else if ("mo".equals(label)) {
                    StartupLog.log("AutoInstall: da bam Mo");
                    setPendingUpdate(false);
                }
                return true;
            }
        } catch (Exception ignored) { }
        return false;
    }
}
