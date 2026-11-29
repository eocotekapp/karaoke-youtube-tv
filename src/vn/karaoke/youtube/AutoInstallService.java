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
 * SAFETY (hard rules, do not relax):
 * - The service ONLY ever sees installer windows: the manifest config
 *   (res/xml/auto_install_service.xml) sets packageNames to the two
 *   installer packages, and onAccessibilityEvent re-checks the package
 *   before touching anything. It NEVER clicks in any other app.
 * - It ONLY clicks Install ("Cài đặt"/"Install") and Open ("Mở"/"Open")
 *   buttons — nothing else, no text fields, no toggles.
 * - It NEVER logs window contents: the only log lines are
 *   "AutoInstall: ..." (service on/off, installer seen, button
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
            // ONLY the system package installer — never any other app.
            if (!PKG_AOSP.equals(p) && !PKG_GOOGLE.equals(p)) return;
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
     * per label so one screen never logs/clicks twice. */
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
                StartupLog.log("AutoInstall: da bam nut " + label);
                return true;
            }
        } catch (Exception ignored) { }
        return false;
    }
}
