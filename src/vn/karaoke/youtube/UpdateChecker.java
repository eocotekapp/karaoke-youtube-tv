package vn.karaoke.youtube;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import androidx.core.content.FileProvider;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * v1.0.42: INSTALL VIA PackageInstaller SESSION (the v1.0.40
 * ACTION_VIEW startActivity was silently dropped by the system on this
 * box — Android 10+ blocks background activity starts, so the log said
 * "mo man hinh cai dat" while no installer window ever appeared and
 * AutoInstallService never saw anything. Now promptInstall() creates a
 * PackageInstaller session, writes the verified APK into it and commits;
 * the SYSTEM then sends STATUS_PENDING_USER_ACTION (with the
 * install-confirmation intent) to InstallStatusReceiver, which starts
 * the confirmation screen. The AutoInstallService taps Install / Open
 * as before. The HIGH-PRIORITY notification stays as the fallback (tap
 * it to open the installer by hand). Still NOT a truly silent install —
 * the system confirmation screen appears and is auto-tapped.
 * v1.0.45: v1.0.42 NEVER installed on this box (v1.0.43/44 sat at
 * state "ready" for 35+ min). ROOT CAUSE: the status PendingIntent
 * was FLAG_IMMUTABLE — the system delivers the session status by
 * FILLING IN the extras, and an immutable PendingIntent silently
 * drops the fill-in, so the receiver always saw status -1 with no
 * extras and did nothing (see installViaSession). The v1.0.42 claim
 * "the SYSTEM opens the confirmation screen itself" was also wrong:
 * the app must start the confirm intent from the receiver, and a
 * background receiver's startActivity can be silently dropped by the
 * Android 10+ background-activity-start restriction — so the receiver
 * now also posts a full-screen-intent notification when the app is
 * not in the foreground and persists the intent for the foreground
 * activity retry, and every step is recorded persistently (see
 * recordStep) so GET /api/update/status tells the truth even when
 * the log channel is dead.
 * v1.0.46: DIRECT UPLOAD (POST /api/update/upload) — the user is
 * tired of Vercel + Downloader + manual install for every version.
 * An APK can now be pushed straight into the app over the Pinggy
 * tunnel; RemoteServer validates it and installUploadedApk() feeds
 * it into the normal session-install flow. The 1-min version.json
 * poll must not clobber an upload install while its confirm waits
 * (see the guard in doCheck).
 * v1.0.27: SELF-UPDATE (semi-auto). The user is tired of installing every
 * new version by hand through Downloader codes, so the app now updates
 * itself — as far as a stock, unrooted box allows.
 *
 * v1.0.40: AUTO-INSTALL. The user is tired of the install screen
 * stopping at "Cài đặt" every release, so the screen is now
 * auto-confirmed: promptInstall() opens the system installer itself
 * (not only when the activity is in the foreground) and the
 * AutoInstallService (AccessibilityService, enabled once by the user in
 * TV Settings -> Accessibility) taps Install for him, then Open.
 * HONEST LIMIT (still true): this is NOT a truly silent install — the
 * install screen still flashes briefly while the service taps Install.
 * A fully silent install would need device-owner / root, which this
 * stock box does not have. The notification stays as the fallback if
 * the installer window cannot be opened from the background.
 *
 * SOURCE OF TRUTH: a stable version file in the public GitHub repo
 * (the parent updates it on every release; the app never hardcodes a
 * version-specific Vercel URL):
 *   https://raw.githubusercontent.com/eocotekapp/karaoke-youtube-tv/main/version.json
 *   {"versionCode": 28, "versionName": "1.0.27-pinggy",
 *    "apkUrl": "https://karaoke-youtube-apk-v24.vercel.app/KaraokeYouTube.apk"}
 * Fetched over plain HTTPS (the box has internet; no Pinggy tunnel
 * involved). The APK is always signed with the same keystore, so
 * installing over the old version works.
 *
 * v1.0.40: POLL EVERY 1 MINUTE (user 2026-11-29: check must be FAST and
 * IMMEDIATE — a new version must download and install at once, not on
 * a 6 h cadence and not only at app start). CHECK_INTERVAL_MS is 1 min
 * while the service runs, gated by the existing 10 s watchdog tick; the
 * first check still fires ~20 s after service start. The primary path
 * is POST /api/update/check, which Mesu calls right after publishing a
 * new version so the box updates within seconds; the 1-min poll is only
 * the safety net if that push never arrives. A 1-min poll costs one
 * tiny version.json GET per minute (plain HTTPS, no tunnel) and uploads
 * NOTHING to the log webhook on routine no-update checks (uploads fire
 * only once per found/downloaded version, as before).
 *
 * LOGS: every step logs "Cap nhat: ..." to StartupLog. The UPDATE upload
 * tag fires ONLY when a new version is found and when a download
 * completes, once per version each — the webhook token caps at 50
 * requests, so routine no-update checks upload NOTHING.
 */
public class UpdateChecker {
    public static final String VERSION_URL =
            "https://raw.githubusercontent.com/eocotekapp/karaoke-youtube-tv/main/version.json";
    private static final String PREFS = "karaoke_prefs";
    private static final long CHECK_INTERVAL_MS = 60L * 1000; // v1.0.40: 1 min (was 6 h — user wants updates FAST, see header)
    private static final long RETRY_AFTER_ERROR_MS = 30L * 60 * 1000; // 30 min
    private static final int NOTIF_UPDATE_ID = 8794;
    private static final String CHANNEL_UPDATE = "karaoke_update";
    private static final String PROVIDER_AUTHORITY_SUFFIX = ".fileprovider";

    private final Context ctx;
    /** v1.0.52: the owning PlayerService (ctx IS the service when
     * constructed from PlayerService.onCreate — the only call site),
     * so the update flow can exit the video. Null when constructed
     * with a plain application context (never in practice). */
    private final PlayerService service;
    /** v1.0.52: the version the video was already exited for — the
     * exit runs once per version, never again on the 1-min poll
     * while the same install is pending. */
    private static final String KEY_EXITED_VERSION = "update_exited_version";
    private volatile boolean checking = false;
    private volatile boolean available = false;
    private volatile int remoteCode = 0;
    private volatile String remoteName = "";
    private volatile String remoteUrl = "";
    /** none / checking / downloading / ready / error / grant (grant = the
     * update is downloaded and verified, but the unknown-sources grant is
     * missing, so no install prompt can be shown yet). */
    private volatile String state = "none";

    // ---------- v1.0.45: last update step / error (persistent) ----------
    // The log webhook caps at 50 requests and DIED at 10:52 on
    // 2026-11-29, so the v1.0.42 install failure was invisible: the
    // panel kept showing state "ready" while nothing installed. The
    // last step + error now live in SharedPreferences and are served by
    // GET /api/update/status (and /api/state) so the truth survives
    // even when the log channel is dead. Step values are short codes
    // ("none" / "checking" / "downloading" / "downloaded" /
    // "session-created" / "session-committed" / "status-<n>" /
    // "confirm-waiting" / "confirm-started" / "confirm-failed" /
    // "installed" / "grant" / "error"); error is "" when there is no
    // failure, otherwise the exact failure text.
    private static final String KEY_LAST_STEP = "update_last_step";
    private static final String KEY_LAST_ERROR = "update_last_error";
    private static final String KEY_LAST_AT = "update_last_at_ms";
    // The version a PackageInstaller session was committed for.
    private static final String KEY_PENDING_CODE = "update_pending_code";
    // A PackageInstaller confirm intent that arrived but could not be
    // started yet (background-activity-start restriction): persisted so
    // KaraokeActivity.onResume can start it from the foreground.
    private static final String KEY_CONFIRM_URI = "update_confirm_uri";
    private static final String KEY_CONFIRM_CODE = "update_confirm_code";
    private static final String KEY_CONFIRM_SINCE = "update_confirm_since_ms";
    /** A pending confirm older than this is stale — re-commit. */
    private static final long CONFIRM_TTL_MS = 10L * 60 * 1000; // 10 min

    public static void recordStep(Context ctx, String step, String error) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_STEP, step == null ? "none" : step)
                    .putString(KEY_LAST_ERROR, error == null ? "" : error)
                    .putLong(KEY_LAST_AT, System.currentTimeMillis())
                    .apply();
        } catch (Exception ignored) { }
    }
    public static String lastStep(Context ctx) {
        try { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_STEP, "none"); }
        catch (Exception e) { return "none"; }
    }
    public static String lastError(Context ctx) {
        try { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_ERROR, ""); }
        catch (Exception e) { return ""; }
    }
    public static long lastAt(Context ctx) {
        try { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_AT, 0); }
        catch (Exception e) { return 0; }
    }
    public static void setPendingInstallCode(Context ctx, int code) {
        try { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PENDING_CODE, code).apply(); }
        catch (Exception ignored) { }
    }
    public static int pendingInstallCode(Context ctx) {
        try { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PENDING_CODE, -1); }
        catch (Exception e) { return -1; }
    }
    /** Remember a confirm intent that still needs to be started. */
    public static void setConfirmPending(Context ctx, int code, String uri) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_CONFIRM_URI, uri == null ? "" : uri)
                    .putInt(KEY_CONFIRM_CODE, code)
                    .putLong(KEY_CONFIRM_SINCE, System.currentTimeMillis())
                    .apply();
        } catch (Exception ignored) { }
    }
    public static void clearConfirmPending(Context ctx) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .remove(KEY_CONFIRM_URI).remove(KEY_CONFIRM_CODE).remove(KEY_CONFIRM_SINCE)
                    .apply();
        } catch (Exception ignored) { }
    }
    /** True when a confirm for this version is waiting and still fresh. */
    public static boolean isConfirmPendingFresh(Context ctx, int code) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String uri = p.getString(KEY_CONFIRM_URI, "");
            if (uri == null || uri.isEmpty()) return false;
            if (p.getInt(KEY_CONFIRM_CODE, -1) != code) return false;
            long since = p.getLong(KEY_CONFIRM_SINCE, 0);
            return System.currentTimeMillis() - since < CONFIRM_TTL_MS;
        } catch (Exception e) { return false; }
    }
    /** True when ANY confirm is pending — used to decide whether
     * abandoning old PackageInstaller sessions is safe. */
    public static boolean hasConfirmPending(Context ctx) {
        try {
            String uri = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_CONFIRM_URI, "");
            return uri != null && !uri.isEmpty();
        } catch (Exception e) { return false; }
    }
    /** v1.0.45: foreground retry — called from KaraokeActivity.onResume.
     * If a confirm intent is pending, start it from the FOREGROUND
     * activity (background-activity-start can never block this) and
     * clear the flag. Never opens an installer for a version this
     * build already has (prefs survive the update) or a stale one. */
    public static void retryConfirmIfPending(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String uri = p.getString(KEY_CONFIRM_URI, "");
            if (uri == null || uri.isEmpty()) return;
            int code = p.getInt(KEY_CONFIRM_CODE, -1);
            long since = p.getLong(KEY_CONFIRM_SINCE, 0);
            if ((code > 0 && code <= ownVersionCode(ctx))
                    || System.currentTimeMillis() - since > CONFIRM_TTL_MS) {
                clearConfirmPending(ctx);
                return;
            }
            Intent confirm = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME);
            clearConfirmPending(ctx);
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(confirm);
            recordStep(ctx, "confirm-started", "");
            StartupLog.log("Cap nhat: mo man hinh xac nhan cai dat (tu activity, ban " + code + ")");
        } catch (Throwable t) {
            recordStep(ctx, "confirm-failed", "mo tu activity LOI: " + t);
            StartupLog.log("Cap nhat: mo man hinh xac nhan tu activity LOI: " + t);
        }
    }

    public UpdateChecker(Context ctx) {
        this.service = (ctx instanceof PlayerService) ? (PlayerService) ctx : null;
        this.ctx = ctx.getApplicationContext();
    }

    /** v1.0.52: a real new version exists — exit the video to the
     * home screen BEFORE downloading, so the user never has to exit
     * manually and watches the banner ("Đang tải bản cập nhật…")
     * while it downloads. Runs once per version. Skipped when the
     * unknown-sources grant is missing (the install cannot proceed
     * anyway — the video keeps playing and the panel shows the
     * grant message). Never called on routine no-update checks:
     * only doCheck()'s code > own branch, the already-downloaded
     * re-prompt and installUploadedApk() reach here.
     * v1.0.54: the exit itself goes via HOME (PlayerService.
     * goHomeForUpdate), not bringActivityToFront — the old path
     * could leave the box stuck on the lock screen (user
     * 2026-11-29 17:10). The banner text is still set here and
     * applies when the user comes back to the app. */
    private void exitVideoForUpdate(int code, String name, String bannerText) {
        try {
            if (prefs().getInt(KEY_EXITED_VERSION, 0) == code) return;
            if (Build.VERSION.SDK_INT >= 26
                    && !ctx.getPackageManager().canRequestPackageInstalls()) {
                StartupLog.log("Cap nhat: chua cap quyen cai dat — khong thoat video (ban " + code + ")");
                return;
            }
            if (service == null) return;
            prefs().edit().putInt(KEY_EXITED_VERSION, code).apply();
            service.exitVideoForUpdate(name);
            KaraokeActivity.showUpdateBanner(bannerText);
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: thoat video de cap nhat LOI: " + t);
        }
    }

    // ---------- state for the panel (/api/state) ----------
    public String getState() { return state; }
    public boolean isAvailable() { return available; }
    public int getRemoteVersionCode() { return remoteCode; }
    public String getRemoteVersionName() { return remoteName; }
    public boolean isAutoUpdate() { return isAutoUpdateEnabled(ctx); }
    public void setAutoUpdate(boolean on) { setAutoUpdateEnabled(ctx, on); }

    // ---------- prefs (same "karaoke_prefs" file the activity uses) ----------
    public static boolean isAutoUpdateEnabled(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("auto_update", true);
        } catch (Exception e) { return true; }
    }
    public static void setAutoUpdateEnabled(Context ctx, boolean on) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto_update", on).apply();
        } catch (Exception ignored) { }
    }
    private SharedPreferences prefs() {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** This build's versionCode (from the installed package). */
    public static int ownVersionCode(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return info == null ? 0 : info.versionCode;
        } catch (Exception e) { return 0; }
    }

    /** v1.0.27: called from the service watchdog (every 10 s, main thread).
     * The actual fetch runs on its own thread; this only gates the cadence. */
    public void maybeCheckPeriodic() {
        try {
            if (checking) return;
            if (!isAutoUpdate()) return;
            long last = prefs().getLong("update_last_check_ms", 0);
            if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return;
            check();
        } catch (Throwable ignored) { }
    }

    /** v1.0.40: remote trigger (POST /api/update/check). Starts a check
     * immediately (bypasses the 1 min poll cadence — check() itself has no
     * cadence gate; maybeCheckPeriodic() is the gated one) and reports
     * what happened, so the panel can toast a short status:
     * "checking" = a check is running (or was just started),
     * "ready" = a verified download was already waiting (the installer
     * is opened again at once), "off" = auto-update is switched off,
     * "error" = the trigger itself threw. Whether the just-started check
     * finds a newer version is visible afterwards via getState() /
     * /api/update/status — the panel polls /api/state (updFoot) anyway.
     * The caller maps these to text. */
    public String triggerCheck() {
        try {
            if (checking) return "checking";
            if (!isAutoUpdate()) return "off";
            if (available && "ready".equals(state)) {
                promptInstall();
                return "ready";
            }
            check();
            return "checking";
        } catch (Throwable t) {
            return "error";
        }
    }

    /** Kick off a check on a background thread (idempotent while one runs). */
    public void check() {
        synchronized (this) {
            if (checking) return;
            checking = true;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try { doCheck(); }
                catch (Throwable t) { fail("ngoai le: " + t); }
                finally { checking = false; }
            }
        }, "update-check").start();
    }

    private void doCheck() {
        if (!isAutoUpdate()) {
            StartupLog.log("Cap nhat: tat (tu cap nhat dang tat)");
            return;
        }
        // v1.0.48: a confirm may already be waiting — check BEFORE
        // stamping state="checking" / recordStep("checking"), or
        // /api/update/status lies about the waiting confirm every
        // minute (the stamp below used to run first, then this guard
        // returned early and left state stuck at "checking" while the
        // install waited). Nothing else in doCheck changes.
        if (isConfirmPendingFresh(ctx, pendingInstallCode(ctx))) return;
        // Mark the attempt now so the watchdog cannot fire a second check
        // while this one runs; on failure the stamp is moved back so the
        // next attempt comes in 30 min instead of 1 min (see fail()).
        prefs().edit().putLong("update_last_check_ms", System.currentTimeMillis()).apply();
        state = "checking";
        recordStep(ctx, "checking", "");
        StartupLog.log("Cap nhat: kiem tra");
        String json = fetchText(VERSION_URL, 10000, 10000);
        if (json == null) { fail("khong tai duoc version.json"); return; }
        int code;
        String name;
        String apkUrl;
        try {
            JSONObject o = new JSONObject(json);
            code = o.optInt("versionCode", -1);
            name = o.optString("versionName", "");
            apkUrl = o.optString("apkUrl", "");
        } catch (Exception e) { fail("version.json loi: " + e); return; }
        if (code <= 0 || apkUrl == null || apkUrl.isEmpty()) { fail("version.json thieu truong"); return; }
        int own = ownVersionCode(ctx);
        if (code <= own) {
            // v1.0.48: the confirm guard moved to the top of doCheck
            // (before the "checking" stamp) — it used to live here,
            // after the stamp had already lied about the install.
            available = false;
            remoteCode = 0;
            remoteName = "";
            remoteUrl = "";
            state = "none";
            StartupLog.log("Cap nhat: dang dung ban moi nhat (" + own + ")");
            return;
        }
        available = true;
        remoteCode = code;
        remoteName = name;
        remoteUrl = apkUrl;
        StartupLog.log("Cap nhat: co ban moi " + code + " " + name);
        // v1.0.52: exit the video to the home screen NOW (before the
        // download) — the user asked for it 2026-11-29 15:52: no
        // manual video exit, the home screen shows "Đang tải bản
        // cập nhật…" while it downloads, then the installer opens.
        exitVideoForUpdate(code, name, "Đang tải bản cập nhật " + name + "…");
        // UPDATE upload #1 (found): once per version — the token caps at
        // 50 requests, so never upload on routine no-update checks.
        try {
            if (prefs().getInt("update_found_version", 0) != code) {
                LogUploader.send("UPDATE");
                prefs().edit().putInt("update_found_version", code).apply();
            }
        } catch (Throwable ignored) { }
        // Already downloaded + verified for this version? Re-prompt the
        // install (notification / direct intent) without re-downloading
        // and without another upload.
        File f = apkFile(code);
        if (prefs().getInt("update_downloaded_version", 0) == code
                && f.exists() && verifyApk(f, code, own)) {
            state = "ready";
            StartupLog.log("Cap nhat: da tai xong (ban " + code + ")");
            promptInstall();
            return;
        }
        download(code, apkUrl, own);
    }

    /** Download the APK to the app cache, verify it, then prompt install. */
    private void download(int code, String apkUrl, int own) {
        state = "downloading";
        recordStep(ctx, "downloading", "");
        StartupLog.log("Cap nhat: dang tai");
        // v1.0.52: (re-)show the banner — a retry after an earlier
        // failure must not leave the old error text on the TV.
        try { KaraokeActivity.showUpdateBanner("Đang tải bản cập nhật " + remoteName + "…"); }
        catch (Throwable ignored) { }
        deleteStaleApks(code);
        File tmp = new File(ctx.getCacheDir(), "karaoke-update-" + code + ".apk.tmp");
        File dst = apkFile(code);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(apkUrl).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "KaraokeYouTube/" + ownVersionCode(ctx));
            int http = c.getResponseCode();
            if (http != 200) { fail("tai APK HTTP " + http); return; }
            InputStream in = c.getInputStream();
            FileOutputStream os = new FileOutputStream(tmp);
            byte[] buf = new byte[32 * 1024];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) { os.write(buf, 0, n); total += n; }
            os.close();
            in.close();
            StartupLog.log("Cap nhat: tai xong " + total + " byte");
            if (!tmp.renameTo(dst)) { fail("doi ten file tai ve that bai"); return; }
            if (!verifyApk(dst, code, own)) {
                try { dst.delete(); } catch (Exception ignored) { }
                fail("file loi (sai package hoac version)");
                return;
            }
            prefs().edit().putInt("update_downloaded_version", code).apply();
            state = "ready";
            recordStep(ctx, "downloaded", "");
            StartupLog.log("Cap nhat: da tai xong");
            // v1.0.52: the download is done — the TV banner now says
            // the installer is opening (promptInstall below).
            try { KaraokeActivity.showUpdateBanner("Đã tải xong — đang mở màn hình cài đặt…"); }
            catch (Throwable ignored) { }
            // UPDATE upload #2 (downloaded): once per version.
            try {
                if (prefs().getInt("update_dl_notified_version", 0) != code) {
                    LogUploader.send("UPDATE");
                    prefs().edit().putInt("update_dl_notified_version", code).apply();
                }
            } catch (Throwable ignored) { }
            promptInstall();
        } catch (Exception e) {
            try { tmp.delete(); } catch (Exception ignored) { }
            fail("tai APK LOI: " + e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** v1.0.27: verify a downloaded APK before prompting install — package
     * must be vn.karaoke.youtube and its versionCode must be exactly the
     * one version.json announced (and newer than this build). Anything else
     * is deleted, never installed. */
    private boolean verifyApk(File f, int code, int own) {
        try {
            PackageInfo info = ctx.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (info == null) return false;
            if (!"vn.karaoke.youtube".equals(info.packageName)) return false;
            if (info.versionCode != code) return false;
            if (info.versionCode <= own) return false;
            return true;
        } catch (Exception e) { return false; }
    }

    private File apkFile(int code) {
        return new File(ctx.getCacheDir(), "karaoke-update-" + code + ".apk");
    }

    /** Drop update APKs of other versions (and stale .tmp files) so the
     * cache never accumulates a download per release. */
    private void deleteStaleApks(int keepCode) {
        try {
            File dir = ctx.getCacheDir();
            File[] files = dir == null ? null : dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("karaoke-update-")
                        && !n.equals("karaoke-update-" + keepCode + ".apk")) {
                    try { f.delete(); } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
    }

    private void fail(String msg) {
        StartupLog.log("Cap nhat: LOI " + msg);
        recordStep(ctx, "error", msg);
        state = "error";
        // v1.0.52: an update was in flight (the video was already
        // exited for it) — say so on the TV banner instead of
        // leaving "Đang tải…" up forever. The banner clears when
        // the user plays again (PlayerService.playNow).
        try {
            if (available && remoteCode > 0) {
                String m = msg == null ? "" : msg;
                if (m.length() > 60) m = m.substring(0, 60) + "…";
                KaraokeActivity.showUpdateBanner("Cập nhật lỗi: " + m);
            }
        } catch (Throwable ignored) { }
        // Retry in 30 min instead of 1 min: move the last-check stamp back.
        try {
            long retryAt = System.currentTimeMillis() - CHECK_INTERVAL_MS + RETRY_AFTER_ERROR_MS;
            prefs().edit().putLong("update_last_check_ms", retryAt).apply();
        } catch (Exception ignored) { }
    }

    /** Plain-HTTPS GET, whole body as a String (null on any failure).
     * Same pattern as LogUploader / RemoteServer.proxyStream. */
    private String fetchText(String urlStr, int connectMs, int readMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setRequestProperty("User-Agent", "KaraokeYouTube/" + ownVersionCode(ctx));
            if (c.getResponseCode() != 200) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append("\n");
            r.close();
            return sb.toString();
        } catch (Exception e) {
            StartupLog.log("Cap nhat: fetch LOI: " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** v1.0.27: show the install prompt for a verified download. Posts a
     * HIGH-PRIORITY notification ("Có bản Karaoke mới <name> — chạm để cài
     * đặt") whose tap fires the system installer by hand.
     * v1.0.40: the installer was ALSO opened directly via ACTION_VIEW
     * startActivity — that call was silently dropped by the system on
     * this box (Android 10+ blocks background activity starts; the log
     * said "mo man hinh cai dat" while no installer window ever
     * appeared, and the TV kept playing MrBeast at 10:39).
     * v1.0.42: the ACTION_VIEW startActivity is GONE. The install now
     * goes through a PackageInstaller session (installViaSession): the
     * SYSTEM opens the confirmation screen itself via
     * STATUS_PENDING_USER_ACTION, which a background start can never
     * block. The notification stays as the fallback. If the user
     * dismisses it (or it fails), nothing nags: the download stays
     * cached and the next check / app start re-prompts (see doCheck()).
     * No grant yet -> no prompt at all (state "grant"): the one-time
     * dialog in KaraokeActivity is the ask path; the next check after the
     * grant re-prompts. */
    public void promptInstall() {
        try {
            if (!available || !"ready".equals(state)) return;
            File f = apkFile(remoteCode);
            if (!f.exists() || !verifyApk(f, remoteCode, ownVersionCode(ctx))) {
                recordStep(ctx, "error", "file chua san sang de cai");
                StartupLog.log("Cap nhat: file chua san sang de cai");
                return;
            }
            if (Build.VERSION.SDK_INT >= 26
                    && !ctx.getPackageManager().canRequestPackageInstalls()) {
                state = "grant";
                recordStep(ctx, "grant", "chua cap quyen cai dat (can mo Cai dat)");
                StartupLog.log("Cap nhat: chua cap quyen cai dat (can mo Cai dat)");
                // v1.0.52: the install cannot proceed — say so on the
                // TV banner (the video was NOT exited for this, see
                // exitVideoForUpdate's grant check).
                try { KaraokeActivity.showUpdateBanner("Cần cấp quyền cài đặt — mở Cài đặt trên TV để cho phép"); }
                catch (Throwable ignored) { }
                return;
            }
            // v1.0.45: a fresh confirm is already waiting for this
            // version (the installer screen is open, or will be opened
            // from the foreground) — do NOT commit another session
            // every minute; that only piles up sessions.
            if (isConfirmPendingFresh(ctx, remoteCode)) {
                StartupLog.log("Cap nhat: man hinh xac nhan dang cho (ban " + remoteCode + ")");
                return;
            }
            Uri uri = FileProvider.getUriForFile(ctx,
                    ctx.getPackageName() + PROVIDER_AUTHORITY_SUFFIX, f);
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_UPDATE, "Karaoke — cập nhật",
                        NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, 2, it,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                            : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(ctx, CHANNEL_UPDATE);
            else b = new Notification.Builder(ctx);
            Notification n = b.setContentTitle("Karaoke YouTube")
                    .setContentText("Có bản Karaoke mới " + remoteName + " — chạm để cài đặt")
                    .setSmallIcon(R.drawable.ic_app)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_UPDATE_ID, n);
            StartupLog.log("Cap nhat: da gui thong bao cai dat (" + remoteName + ")");
            // v1.0.54: say plainly that the installer screen is
            // being opened (the next log lines come from
            // InstallStatusReceiver / AutoInstallService).
            StartupLog.log("Cap nhat: dang mo man hinh cai dat (" + remoteName + ")");
            // v1.0.42: session install (see installViaSession). The old
            // direct startActivity(it) is deliberately gone — it was
            // silently dropped on this box.
            installViaSession(f, remoteCode);
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: prompt LOI: " + t);
        }
    }

    /** v1.0.46: install an APK uploaded DIRECTLY to the box via
     * POST /api/update/upload (RemoteServer) — no Vercel, no
     * Downloader, no manual step for future updates. The file was
     * already validated by the caller (right package, versionCode
     * newer than this build); it is re-verified here, moved into
     * the normal update slot (karaoke-update-<code>.apk), marked
     * downloaded, and handed to the normal promptInstall() flow
     * (PackageInstaller session, v1.0.45 fixed). The 1-min
     * version.json poll can NOT clobber this while a confirm waits
     * (see the doCheck guard). */
    public void installUploadedApk(File uploaded, int code) {
        try {
            int own = ownVersionCode(ctx);
            if (uploaded == null || !uploaded.exists() || code <= own) {
                recordStep(ctx, "error", "file upload khong hop le");
                StartupLog.log("Cap nhat: file upload khong hop le");
                return;
            }
            if (!verifyApk(uploaded, code, own)) {
                try { uploaded.delete(); } catch (Exception ignored) { }
                recordStep(ctx, "error", "file upload loi (sai package hoac version)");
                StartupLog.log("Cap nhat: file upload loi (sai package hoac version)");
                return;
            }
            deleteStaleApks(code);
            File dst = apkFile(code);
            boolean moved = false;
            try { moved = uploaded.renameTo(dst); } catch (Exception ignored) { }
            if (!moved) {
                // Same cache dir in practice — copy as a fallback.
                try {
                    InputStream in = new FileInputStream(uploaded);
                    FileOutputStream os = new FileOutputStream(dst);
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    os.close();
                    in.close();
                    uploaded.delete();
                    moved = true;
                } catch (Exception e) {
                    recordStep(ctx, "error", "chuyen file upload LOI: " + e);
                    StartupLog.log("Cap nhat: chuyen file upload LOI: " + e);
                    return;
                }
            }
            available = true;
            remoteCode = code;
            try {
                PackageInfo info = ctx.getPackageManager().getPackageArchiveInfo(dst.getAbsolutePath(), 0);
                remoteName = (info != null && info.versionName != null) ? info.versionName : "";
            } catch (Exception ignored) { remoteName = ""; }
            remoteUrl = "upload";
            prefs().edit().putInt("update_downloaded_version", code).apply();
            state = "ready";
            recordStep(ctx, "downloaded", "");
            StartupLog.log("Cap nhat: da nhan file upload (ban " + code + ")");
            // v1.0.52: same auto-exit as the version.json path — the
            // user must not have to exit the video by hand for an
            // uploaded APK either.
            exitVideoForUpdate(code, remoteName, "Đã nhận bản " + remoteName + " — đang cài đặt…");
            promptInstall();
        } catch (Throwable t) {
            recordStep(ctx, "error", "cai file upload LOI: " + t);
            StartupLog.log("Cap nhat: cai file upload LOI: " + t);
        }
    }

    /** v1.0.42: install the verified APK through a PackageInstaller
     * session. The app only writes the APK into the session and commits;
     * the SYSTEM then sends STATUS_PENDING_USER_ACTION (with the
     * install-confirmation intent) to InstallStatusReceiver, which
     * starts the confirmation screen. AutoInstallService taps Install /
     * Open on that screen as before. On any failure the session is
     * abandoned, the pending-update flag is cleared and state goes to
     * "error" (the 1-min poll retries).
     * v1.0.45 — WHY v1.0.42 NEVER INSTALLED (root cause, code evidence):
     * the status PendingIntent below was created with FLAG_IMMUTABLE.
     * The system delivers the session status by FILLING IN the extras
     * (EXTRA_STATUS / EXTRA_STATUS_MESSAGE / EXTRA_INTENT) into that
     * PendingIntent — an immutable PendingIntent silently drops the
     * fill-in, so the receiver always saw status -1 with no extras:
     * session committed, state stayed "ready", no confirm screen, no
     * error, and the next 1-min poll committed yet another dead
     * session — for 35+ minutes (v1.0.43/44 never installed). The log
     * token was full at the time, so the "session status -1" lines
     * were never seen. The status PendingIntent MUST be mutable (see
     * the flag code below). The v1.0.42 header claim "the SYSTEM opens
     * the confirmation screen itself" was also wrong — the app must
     * start the confirm intent from the receiver, and a background
     * receiver's startActivity can be silently dropped by the Android
     * 10+ background-activity-start restriction, so InstallStatusReceiver
     * now also posts a full-screen-intent notification when the app is
     * not in the foreground and persists the intent for the foreground
     * activity retry. */
    private void installViaSession(File apk, int code) {
        PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(ctx.getPackageName());
        // NOTE: no setRequireUserAction() call — the SDK's android.jar
        // has no such method, and the session default IS
        // USER_ACTION_REQUIRED anyway: commit() returns
        // STATUS_PENDING_USER_ACTION and the system sends the
        // confirmation intent to InstallStatusReceiver (which is
        // exactly what we want — the AutoInstallService taps Install
        // on it).
        // v1.0.45: a pending confirm for an OLDER version is stale —
        // this commit replaces it; clear it so the activity never
        // opens the old version's installer.
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!p.getString(KEY_CONFIRM_URI, "").isEmpty()
                    && p.getInt(KEY_CONFIRM_CODE, -1) != code) {
                clearConfirmPending(ctx);
            }
        } catch (Exception ignored) { }
        // v1.0.45: drop our own stale sessions from earlier attempts
        // (the 1-min poll used to commit a new one every minute while
        // the confirm never appeared). Never abandon while a confirm
        // is pending — the user may be looking at that installer.
        if (!hasConfirmPending(ctx)) {
            try {
                for (PackageInstaller.SessionInfo si : installer.getMySessions()) {
                    try { installer.abandonSession(si.getSessionId()); } catch (Exception ignored) { }
                }
            } catch (Throwable ignored) { }
        }
        setPendingInstallCode(ctx, code);
        int sessionId = -1;
        PackageInstaller.Session session = null;
        try {
            sessionId = installer.createSession(params);
            recordStep(ctx, "session-created", "");
            StartupLog.log("Cap nhat: tao session " + sessionId);
            session = installer.openSession(sessionId);
            OutputStream out = session.openWrite("package", 0, apk.length());
            InputStream in = new FileInputStream(apk);
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            session.fsync(out);
            out.close();
            in.close();
            StartupLog.log("Cap nhat: ghi APK xong");
            Intent statusIntent = new Intent(ctx, InstallStatusReceiver.class);
            statusIntent.setAction(InstallStatusReceiver.ACTION);
            // v1.0.45 — THE FIX: this PendingIntent MUST be mutable.
            // The system delivers the session status by FILLING IN
            // EXTRA_STATUS / EXTRA_STATUS_MESSAGE / EXTRA_INTENT; an
            // immutable PendingIntent silently drops the fill-in, so
            // the receiver saw status -1 with no extras forever (see
            // the header above). On API <31 a PendingIntent is mutable
            // by default; on API 31+ FLAG_MUTABLE (0x02000000 — the
            // constant is not in the API-30 android.jar, hence the
            // literal) must be set explicitly. Never put
            // FLAG_IMMUTABLE here.
            int statusFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) statusFlags |= 0x02000000; // FLAG_MUTABLE
            PendingIntent statusPi = PendingIntent.getBroadcast(ctx, 3, statusIntent, statusFlags);
            AutoInstallService.setPendingUpdate(true);
            // v1.0.54: say NOW whether the auto-install service is
            // actually enabled — if it is not, the installer will
            // sit at "Cài đặt" until the user taps it by hand, and
            // the log must say why instead of staying silent.
            StartupLog.log("Cap nhat: AutoInstall "
                    + (AutoInstallService.isEnabled(ctx)
                            ? "dang bat"
                            : "CHUA bat — can bat trong Cai dat > Tro nang (Karaoke Auto-Install)"));
            session.commit(statusPi.getIntentSender());
            recordStep(ctx, "session-committed", "");
            StartupLog.log("Cap nhat: commit session " + sessionId);
        } catch (Throwable t) {
            recordStep(ctx, "error", "session LOI: " + t);
            StartupLog.log("Cap nhat: session LOI: " + t);
            AutoInstallService.setPendingUpdate(false);
            if (session != null) {
                try { session.abandon(); } catch (Exception ignored) { }
            }
            state = "error";
        }
    }

    /** v1.0.27: called from KaraokeActivity.onResume — the user may have
     * just granted unknown-sources in Settings, so if the state is "grant"
     * and the grant is now given, re-run the check at once (the cached
     * download is verified, not re-downloaded) instead of waiting up to
     * 1 min for the next periodic check. */
    public void recheckAfterGrant() {
        try {
            if (!"grant".equals(state)) return;
            if (Build.VERSION.SDK_INT >= 26
                    && !ctx.getPackageManager().canRequestPackageInstalls()) return;
            StartupLog.log("Cap nhat: da cap quyen cai dat, kiem tra lai");
            check();
        } catch (Throwable ignored) { }
    }
}
