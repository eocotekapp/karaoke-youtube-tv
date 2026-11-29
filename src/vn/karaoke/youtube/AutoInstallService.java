package vn.karaoke.youtube;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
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
 * v1.0.54 AUDIT (user 2026-11-29 17:10: "không biết nó có bấm
 * đúng nút Cài đặt không, và có tự mở app sau khi cài xong không"):
 * the v1.0.53 install DID reopen the app (log 17:03:51 "Cap nhat:
 * da cai xong, mo lai app" — that line is UpdateRelaunchReceiver's
 * MY_PACKAGE_REPLACED handler), but NO log line ever proved the
 * service tapped Install: the service logged NOTHING on failure,
 * so a missed button was invisible. Code audit found three real
 * defects, all fixed here:
 * (a) android:id/button1 was tried as "cai dat" BEFORE any text
 *     match. On the FINISHED screen button1 is "Xong"/"Done", so
 *     the service could tap Done (and log it as "da bam Cai dat")
 *     instead of "Mở" — the app then reopened only via the
 *     receiver, not via the service. Fixed: text/content-desc
 *     matching first; button1 is used only as a last resort and
 *     only when the screen's buttons prove which screen it is
 *     (no Open/Done text = confirm screen -> Install; Open text
 *     present = finished screen -> Open).
 * (b) clickByTextWalk gave up after the FIRST matching node whose
 *     click failed (e.g. a non-clickable title TextView saying
 *     "Cài đặt" with a non-clickable parent) without looking for
 *     the real Button with the same text deeper in the tree.
 *     Fixed: finders return the first CLICKABLE match (node or
 *     clickable ancestor); every match is tried.
 * (c) No failure logging at all. Fixed: while an update is
 *     pending, the service logs the installer window's clickable
 *     button texts (UI labels only — "Cài đặt", "Hủy", ... — never
 *     user content) and an explicit "khong thay nut Cai dat/Mo"
 *     line when no Install/Open button could be found. The user
 *     asked for exactly this proof (2026-11-29 17:10). Every
 *     successful tap logs WHICH button was tapped (id / text /
 *     content-desc), so the next install is provable from the log.
 * Also new: content-description matching (some installers expose
 * Install only as content-desc), and isEnabled() so the update
 * flow can warn in the log when the service was never enabled.
 *
 * SAFETY (hard rules, do not relax):
 * - The service ONLY clicks Install ("Cài đặt"/"Install") and Open
 *   ("Mở"/"Open") buttons, and only inside a package whose name is a
 *   known installer or contains "packageinstaller"/"installer".
 * - Button-text logging happens ONLY inside installer packages
 *   while an update install is pending (see (c) above); the only
 *   other log lines are "AutoInstall: ..." (service on/off, window
 *   package seen, button clicked / not found). No other window
 *   content is ever logged.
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

    /** v1.0.54: true when the user has enabled this service in
     * TV Settings -> Accessibility. Used by the update flow to warn
     * in the log when auto-install cannot work (service never
     * enabled) instead of leaving the installer sitting at
     * "Cài đặt" with no explanation. */
    public static boolean isEnabled(Context ctx) {
        try {
            AccessibilityManager am = (AccessibilityManager)
                    ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            String pkg = ctx.getPackageName();
            for (AccessibilityServiceInfo info
                    : am.getEnabledAccessibilityServiceList(
                            AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                if (info == null || info.getResolveInfo() == null
                        || info.getResolveInfo().serviceInfo == null) continue;
                if (pkg.equals(info.getResolveInfo().serviceInfo.packageName)) return true;
            }
        } catch (Exception ignored) { }
        return false;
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
                // v1.0.54: collect the window's clickable button
                // texts ONCE (UI labels only, installer packages
                // only) — they gate the button1 fallback (which
                // screen is this?) and they are the proof in the
                // log when no button could be found.
                List<String> btnTexts = clickableTexts(root);
                if (pendingUpdate) logButtons(p, btnTexts);
                // Install first, then Open on the finished screen.
                // One click per event at most.
                if (clickInstall(root, btnTexts)) return;
                if (clickOpen(root, btnTexts)) return;
                if (pendingUpdate) logNoButton(p, btnTexts);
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

    /** v1.0.54: tap the Install button. Order matters (see the
     * v1.0.54 audit in the header): legacy ok_button ids first,
     * then exact text, then content-description, and
     * android:id/button1 ONLY as a last resort — and only when the
     * window's buttons prove this is the CONFIRM screen (no
     * Open/Done text), never on the finished screen where button1
     * is "Xong". Returns true when a tap succeeded. */
    private boolean clickInstall(AccessibilityNodeInfo root, List<String> btnTexts) {
        if (clickById(root, ID_OK_AOSP, "cai dat", "id:ok_button")) return true;
        if (clickById(root, ID_OK_GOOGLE, "cai dat", "id:ok_button")) return true;
        String hit = findByText(root, TEXT_INSTALL);
        if (hit != null && tryClickText(root, TEXT_INSTALL, "cai dat", "text:" + hit)) return true;
        hit = findByDesc(root, TEXT_INSTALL);
        if (hit != null && tryClickDesc(root, TEXT_INSTALL, "cai dat", "desc:" + hit)) return true;
        if (!hasAny(btnTexts, TEXT_OPEN) && !hasAny(btnTexts, TEXT_DONE)) {
            if (clickById(root, ID_BUTTON1, "cai dat", "id:button1")) return true;
        }
        return false;
    }

    /** v1.0.54: tap the Open button on the finished screen. Text
     * and content-description first; android:id/button1 only when
     * the window actually shows an Open button (on the finished
     * screen button1 IS Open — on the confirm screen it is
     * Install, so it must never be tried here). */
    private boolean clickOpen(AccessibilityNodeInfo root, List<String> btnTexts) {
        String hit = findByText(root, TEXT_OPEN);
        if (hit != null && tryClickText(root, TEXT_OPEN, "mo", "text:" + hit)) return true;
        hit = findByDesc(root, TEXT_OPEN);
        if (hit != null && tryClickDesc(root, TEXT_OPEN, "mo", "desc:" + hit)) return true;
        if (hasAny(btnTexts, TEXT_OPEN)) {
            if (clickById(root, ID_BUTTON1, "mo", "id:button1")) return true;
        }
        return false;
    }

    private static final String[] TEXT_DONE = {"Xong", "Done"};

    /** True when any of the collected button texts equals one of
     * the targets (case-insensitive). */
    private static boolean hasAny(List<String> btnTexts, String[] targets) {
        if (btnTexts == null) return false;
        for (String t : btnTexts) {
            for (String want : targets) {
                if (want.equalsIgnoreCase(t)) return true;
            }
        }
        return false;
    }

    /** v1.0.54: collect the texts of the window's clickable nodes
     * (UI labels only, capped) — used to tell the confirm screen
     * from the finished screen and as the proof in the log. Also
     * collects content-descriptions of clickable nodes without
     * text (prefixed "desc:"). */
    private static List<String> clickableTexts(AccessibilityNodeInfo root) {
        List<String> out = new ArrayList<String>();
        collectClickableTexts(root, out);
        return out;
    }

    private static void collectClickableTexts(AccessibilityNodeInfo node, List<String> out) {
        if (node == null || out.size() >= 12) return;
        try {
            if (node.isClickable()) {
                CharSequence t = node.getText();
                if (t != null) {
                    String s = t.toString().trim();
                    if (!s.isEmpty()) {
                        if (s.length() > 24) s = s.substring(0, 24);
                        if (!out.contains(s)) out.add(s);
                    }
                }
                CharSequence d = node.getContentDescription();
                if (d != null) {
                    String s = d.toString().trim();
                    if (!s.isEmpty()) {
                        if (s.length() > 24) s = s.substring(0, 24);
                        String ds = "desc:" + s;
                        if (!out.contains(ds)) out.add(ds);
                    }
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try { collectClickableTexts(child, out); }
                finally { try { child.recycle(); } catch (Exception ignored) { } }
            }
        } catch (Exception ignored) { }
    }

    /** Log the installer window's button texts (UI labels only,
     * installer packages only, while an update is pending).
     * Deduped: the same package + same texts within 10 s is not
     * logged twice. */
    private static String lastBtnLogKey = null;
    private static long lastBtnLogMs = 0;

    private void logButtons(String pkg, List<String> btnTexts) {
        try {
            String key = pkg + "|" + btnTexts.toString();
            long now = System.currentTimeMillis();
            if (key.equals(lastBtnLogKey) && now - lastBtnLogMs < 10000) return;
            lastBtnLogKey = key;
            lastBtnLogMs = now;
            StartupLog.log("AutoInstall: cua so " + pkg + " nut: " + btnTexts);
        } catch (Exception ignored) { }
    }

    /** v1.0.54: no Install/Open button could be found in this
     * installer window — say so plainly (with the texts that WERE
     * there) instead of staying silent. Debounced 10 s. */
    private static long lastNoBtnMs = 0;

    private void logNoButton(String pkg, List<String> btnTexts) {
        try {
            long now = System.currentTimeMillis();
            if (now - lastNoBtnMs < 10000) return;
            lastNoBtnMs = now;
            StartupLog.log("AutoInstall: khong thay nut Cai dat/Mo trong " + pkg
                    + " (nut thay: " + btnTexts + ")");
        } catch (Exception ignored) { }
    }

    private boolean clickById(AccessibilityNodeInfo root, String viewId, String label, String detail) {
        try {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            if (nodes == null) return false;
            for (AccessibilityNodeInfo n : nodes) {
                try {
                    if (n != null && n.isEnabled() && tryClick(n, label, detail)) return true;
                } finally {
                    try { if (n != null) n.recycle(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Find the text of the first node whose text exactly matches
     * one of the targets (case-insensitive). Returns the matched
     * text, or null. v1.0.54: the finder only FINDS — the click
     * happens in tryClickText, which tries every match instead of
     * giving up after the first unclickable one (old defect). */
    private String findByText(AccessibilityNodeInfo node, String[] targets) {
        if (node == null) return null;
        try {
            CharSequence t = node.getText();
            if (t != null) {
                String s = t.toString().trim();
                for (String want : targets) {
                    if (want.equalsIgnoreCase(s)) return s;
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try {
                    String hit = findByText(child, targets);
                    if (hit != null) return hit;
                } finally {
                    try { child.recycle(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Same as findByText, but matches content-description (some
     * installers expose Install only as content-desc). */
    private String findByDesc(AccessibilityNodeInfo node, String[] targets) {
        if (node == null) return null;
        try {
            CharSequence d = node.getContentDescription();
            if (d != null) {
                String s = d.toString().trim();
                for (String want : targets) {
                    if (want.equalsIgnoreCase(s)) return s;
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try {
                    String hit = findByDesc(child, targets);
                    if (hit != null) return hit;
                } finally {
                    try { child.recycle(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Click the first node matching targets by text — tries EVERY
     * match in tree order (node or its clickable ancestor) instead
     * of stopping at the first one that fails (old defect). */
    private boolean tryClickText(AccessibilityNodeInfo root, String[] targets, String label, String detail) {
        return tryClickWalk(root, targets, true, label, detail);
    }

    /** Same as tryClickText, but matches content-description. */
    private boolean tryClickDesc(AccessibilityNodeInfo root, String[] targets, String label, String detail) {
        return tryClickWalk(root, targets, false, label, detail);
    }

    private boolean tryClickWalk(AccessibilityNodeInfo node, String[] targets, boolean byText,
                                 String label, String detail) {
        if (node == null) return false;
        try {
            CharSequence t = byText ? node.getText() : node.getContentDescription();
            if (t != null) {
                String s = t.toString().trim();
                for (String want : targets) {
                    if (want.equalsIgnoreCase(s)) {
                        if (tryClick(node, label, detail)) return true;
                        // v1.0.54: this match could not be clicked —
                        // keep looking for another node with the
                        // same text instead of giving up.
                        break;
                    }
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try {
                    if (tryClickWalk(child, targets, byText, label, detail)) return true;
                } finally {
                    try { child.recycle(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Click a node if it is clickable (or its parent is) — debounced
     * per label so one screen never logs/clicks twice. On a successful
     * Open tap the install is done, so the pending-update flag clears.
     * v1.0.54: the log names WHICH button was tapped (detail) so the
     * next install is provable from the log. */
    private boolean tryClick(AccessibilityNodeInfo node, String label, String detail) {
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
                    StartupLog.log("AutoInstall: da bam Cai dat (" + detail + ")");
                } else if ("mo".equals(label)) {
                    StartupLog.log("AutoInstall: da bam Mo (" + detail + ")");
                    setPendingUpdate(false);
                }
                return true;
            }
        } catch (Exception ignored) { }
        return false;
    }
}
