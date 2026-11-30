package vn.karaoke.youtube;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;

/**
 * Floating QR overlay — visible over ANY app and over the home screen/launcher.
 * WindowManager overlay (TYPE_APPLICATION_OVERLAY on API 26+, TYPE_PHONE below),
 * FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL so it never steals D-pad focus.
 *
 * GATHIN ORIGINAL (measured from tvhome-new.apk, classes5.dex — read-only):
 * MesuHome.build() puts a white rounded card on the launcher home screen with
 *   - QR ImageView 132dp x 132dp  (const/16 132, MesuUi.dp(ctx,132))
 *   - card: white GradientDrawable, corner radius 12dp, padding 9dp (left/top/
 *     right) and 6dp (bottom) — the "Karaoke" label was removed in v1.0.33
 *   - position: FrameLayout gravity 0x00800053 = BOTTOM|START (bottom-LEFT),
 *     margins 16dp left / 16dp bottom; refreshed every 45 s
 *   - bitmap: MesuUi.qrBitmap(url, px) — quiet zone 2 modules each side
 * (The other Gathin QR, in the MesuSettings activity, is 190dp centred in a
 * settings screen — that is NOT the floating one, so it is not used here.)
 * This overlay reproduces that card's styling as its base size.
 * v1.0.20 (user, 2026-11-28): base size is 96dp (not the Gathin 132dp)
 * and the anchor is TOP-LEFT (not bottom-left) — the user wants the QR
 * smaller and at the top-left corner of the screen.
 * v1.0.26 (user, 2026-11-28 — "Cai tv t co 300dp thoi" + "May dua a cai QR
 * to the"): base size is now 64dp, playing 48dp. 64dp = 128 physical px on
 * this 320dpi box, ~2.8px per module for the v5 panel URL — still scannable
 * from the couch, and half the Gathin original's 132dp.
 *
 * HOME-SCREEN 3x RULE — REMOVED in v1.0.26. It used to grow the card to 3x
 * (QR 288dp) while the launcher/home screen was in the foreground, via
 * UsageStatsManager home detection (asked for on a one-time prompt in
 * v1.0.24). The user's TV photo 2026-11-28 11:09 showed the card at ~0.32
 * of the screen width — he hates it ("May dua a cai QR to the") and has
 * asked for a SMALL QR twice already. The QR is now 64dp EVERYWHERE
 * including the home screen; the 3x branch, the home detection and the
 * usage-access prompt are all deleted, and PACKAGE_USAGE_STATS is gone
 * from the manifest.
 * v1.0.22: while a video is playing the QR shrinks to 48dp
 * instead of 64dp — the playing size wins over the tap toggle, so the
 * card covers less of the video.
 * v1.0.33 (user, 2026-11-28): label removed; anchor moved to TOP-RIGHT.
 *
 * TWO STATES ONLY (user rule, 2026-11-27):
 *   - Pinggy connected  -> QR visible, showing the CURRENT Pinggy public URL.
 *   - Pinggy down / reconnecting -> QR HIDDEN completely (never the LAN URL).
 * The QR updates automatically whenever Pinggy reconnects with a new URL.
 *
 * Touch: tap toggles small (64dp <-> 48dp); drag moves it to any corner;
 * long-press hides it until the next Pinggy URL change. On/off toggle in prefs
 * ("karaoke_overlay" / "overlay_enabled", also via /api/overlay).
 * QR is drawn by the hand-rolled QrMatrix encoder — no QR library bundled.
 *
 * v1.0.62 (user, 2026-11-30): position, size and white-border padding
 * are now user settings in the panel Settings tab (endpoint
 * /api/qrsettings), stored in the same "karaoke_overlay" prefs:
 *   - "qr_pos": "tl" | "tr" | "bl" | "br" (default "tr" = top-right,
 *     the v1.0.33 anchor — the default look is unchanged).
 *   - "qr_size": QR edge in dp, 32..128 (default 64 — the v1.0.26
 *     size). While playing it shrinks to 3/4 of the chosen size
 *     (64 -> 48, exactly the old playing size).
 *   - "qr_pad": white-border padding in dp, 0..16 (default 4 — the
 *     old side padding; the bottom padding stays 1dp less, so the
 *     default card is pixel-identical to before).
 * The service re-reads the prefs on every 1.5 s tick and applies a
 * change at once (a position change re-anchors to the chosen corner;
 * a drag still wins until the next settings change). The endpoint
 * also calls applySettingsNow() so the change lands immediately
 * instead of waiting for the next tick.
 */
public class QrOverlayService extends Service {
    public static final String PREFS = "karaoke_overlay";

    // --- v1.0.62: QR settings (panel Settings tab, /api/qrsettings) ---
    public static final String KEY_POS = "qr_pos";
    public static final String KEY_SIZE = "qr_size";
    public static final String KEY_PAD = "qr_pad";
    public static final String POS_TL = "tl";
    public static final String POS_TR = "tr";
    public static final String POS_BL = "bl";
    public static final String POS_BR = "br";
    public static final String DEF_POS = POS_TR; // v1.0.33 anchor, unchanged
    public static final int DEF_SIZE_DP = 64; // v1.0.26 base size, unchanged
    public static final int DEF_PAD_DP = 4; // old side padding, unchanged
    public static final int MIN_SIZE_DP = 32;
    public static final int MAX_SIZE_DP = 128;
    public static final int MAX_PAD_DP = 16;
    /** Playing size = 3/4 of the chosen size (64 -> 48, the old value). */
    private static final int PLAYING_NUM = 3;
    private static final int PLAYING_DEN = 4;

    /** QR position ("tl"/"tr"/"bl"/"br"), default top-right. */
    public static String getPos(Context ctx) {
        try {
            String p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_POS, DEF_POS);
            if (POS_TL.equals(p) || POS_TR.equals(p) || POS_BL.equals(p) || POS_BR.equals(p)) return p;
        } catch (Exception ignored) { }
        return DEF_POS;
    }
    /** QR edge in dp, 32..128, default 64. */
    public static int getSizeDp(Context ctx) {
        try {
            int s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(KEY_SIZE, DEF_SIZE_DP);
            if (s < MIN_SIZE_DP) return MIN_SIZE_DP;
            if (s > MAX_SIZE_DP) return MAX_SIZE_DP;
            return s;
        } catch (Exception ignored) { }
        return DEF_SIZE_DP;
    }
    /** White-border padding in dp, 0..16, default 4. */
    public static int getPadDp(Context ctx) {
        try {
            int p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(KEY_PAD, DEF_PAD_DP);
            if (p < 0) return 0;
            if (p > MAX_PAD_DP) return MAX_PAD_DP;
            return p;
        } catch (Exception ignored) { }
        return DEF_PAD_DP;
    }
    /** Persist QR settings. Null pos / negative size / negative pad
     * mean "keep the current value"; a PROVIDED value outside its
     * range is rejected and nothing is persisted. Returns false on
     * a rejected value. Applies immediately via applySettingsNow(). */
    public static boolean set(Context ctx, String pos, int size, int pad) {
        String oldPos = getPos(ctx);
        int oldSize = getSizeDp(ctx);
        int oldPad = getPadDp(ctx);
        String newPos = oldPos;
        int newSize = oldSize;
        int newPad = oldPad;
        if (pos != null) {
            if (!POS_TL.equals(pos) && !POS_TR.equals(pos)
                    && !POS_BL.equals(pos) && !POS_BR.equals(pos)) return false;
            newPos = pos;
        }
        if (size >= 0) {
            if (size < MIN_SIZE_DP || size > MAX_SIZE_DP) return false;
            newSize = size;
        }
        if (pad >= 0) {
            if (pad > MAX_PAD_DP) return false;
            newPad = pad;
        }
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_POS, newPos)
                    .putInt(KEY_SIZE, newSize)
                    .putInt(KEY_PAD, newPad)
                    .apply();
        } catch (Exception ignored) { }
        applySettingsNow();
        return true;
    }
    /** Re-anchor + resize at once (called by set() and by the tick
     * when the prefs changed under the service). No-op before the
     * service exists. */
    public static void applySettingsNow() {
        QrOverlayService s = instance;
        if (s == null || s.handler == null) return;
        s.handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (instance == null) return;
                    instance.anchored = true;
                    instance.applyPosition();
                    instance.applySize();
                } catch (Throwable ignored) { }
            }
        });
    }

    // v1.0.20: base QR was 96dp (Gathin 132dp), top-left anchor.
    // v1.0.26: base QR 64dp, playing 48dp (user: "Cai tv t co 300dp thoi").
    // v1.0.62: both are now user settings (qr_size / playing = 3/4 of
    // it); the defaults below are the old values, so nothing changes
    // until the user touches the Settings tab. The old side/bottom
    // padding (4dp/3dp) lives on in padSideDp()/padBottomDp().
    private static final int CARD_RADIUS_DP = 12;
    private static final int MARGIN_DP = 16;

    private static final long POLL_MS = 1500; // Pinggy URL refresh

    private WindowManager wm;
    private LinearLayout card;
    private ImageView qrView;
    private WindowManager.LayoutParams params;
    private Handler handler;
    private String currentUrl = "";
    private boolean userHidden = false;
    private boolean added = false;
    private boolean anchored = true; // chosen corner until the user drags
    private boolean manualSmall = false; // v1.0.26: tap toggles base <-> playing size
    private boolean playingShrunk = false; // v1.0.22: QR shrunk while playing
    // v1.0.62: last settings applied (tick re-reads prefs; a change
    // re-anchors/resizes at once — see refreshQr()).
    private String lastAppliedPos = null;
    private int lastAppliedSize = -1;
    private int lastAppliedPad = -1;
    private int screenW, screenH;

    // v1.0.24: static instance so PlayerService can bring the QR back on
    // top after adding the fullscreen video overlay (same-type windows
    // stack by add order; the video would otherwise cover the QR).
    private static QrOverlayService instance;
    public static QrOverlayService getInstance() { return instance; }

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("overlay_enabled", true);
    }
    /** Overlay permission granted (needed before starting the service at all). */
    public static boolean canShow(Context ctx) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
    }
    public static void setEnabled(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("overlay_enabled", on).apply();
        Intent i = new Intent(ctx, QrOverlayService.class);
        if (on) {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } else {
            ctx.stopService(i);
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        // MUST call startForeground() FIRST, before anything else.
        // A service started with startForegroundService() has ~5 s to call
        // startForeground() — even when it is about to stop itself. The old
        // code checked overlay permission first and called stopSelf() without
        // startForeground(), and Android killed the WHOLE app process with
        // RemoteServiceException ("did not then call startForeground()").
        // That was the crash on the FPT Play 650 (log 2026-11-27 22:21).
        startForegroundQuiet();
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            stopSelf(); // no overlay permission yet — QR stays off, app lives
            return;
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;

        card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(CARD_RADIUS_DP));
        card.setBackground(bg);
        // v1.0.62: padding from settings (default 4/3 = the old card).
        card.setPadding(dp(padSideDp()), dp(padSideDp()),
                dp(padSideDp()), dp(padBottomDp()));

        qrView = new ImageView(this);
        qrView.setScaleType(ImageView.ScaleType.FIT_XY);
        qrView.setLayoutParams(new LinearLayout.LayoutParams(
                dp(getSizeDp(this)), dp(getSizeDp(this))));
        card.addView(qrView);


        card.setVisibility(View.GONE); // hidden until a Pinggy URL exists
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        int baseQr = getSizeDp(this);
        params = new WindowManager.LayoutParams(
                dp(baseQr + 2 * padSideDp()),
                dp(baseQr + padSideDp() + padBottomDp()),
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = gravityFor(getPos(this));
        params.x = dp(MARGIN_DP);
        params.y = dp(MARGIN_DP); // chosen corner, 16dp margins (v1.0.33)
        card.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int downX, downY;
            private long downTime;
            private boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX(); downRawY = e.getRawY();
                        downX = params.x; downY = params.y;
                        downTime = System.currentTimeMillis();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = (int) (e.getRawX() - downRawX);
                        int dy = (int) (e.getRawY() - downRawY);
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) moved = true;
                        if (moved) {
                            anchored = false;
                            // v1.0.62: x/y are offsets from the gravity
                            // edge — END gravity counts from the RIGHT,
                            // BOTTOM gravity from the BOTTOM, so the
                            // sign flips with the corner.
                            boolean end = (params.gravity & Gravity.END) == Gravity.END;
                            boolean bottom = (params.gravity & Gravity.BOTTOM) == Gravity.BOTTOM;
                            params.x = end ? downX - dx : downX + dx;
                            params.y = bottom ? downY - dy : downY + dy;
                            clampPosition();
                            try { wm.updateViewLayout(card, params); } catch (Exception ignored) { }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP: {
                        long dt = System.currentTimeMillis() - downTime;
                        if (!moved && dt > 600) {
                            // long-press: hide until the next Pinggy URL change
                            userHidden = true;
                            card.setVisibility(View.GONE);
                        } else if (!moved) {
                            // v1.0.26: tap toggles small (base <-> 3/4).
                            // The old manual 3x enlarge is gone with the
                            // home-screen 3x rule — the QR never exceeds
                            // the chosen size anymore.
                            manualSmall = !manualSmall;
                            refreshQr();
                        }
                        return true;
                    }
                }
                return true;
            }
        });
        try {
            wm.addView(card, params);
            added = true;
        } catch (Exception e) {
            stopSelf();
            return;
        }
        applySize(); // chosen size from settings (default 64dp)
        lastAppliedPos = getPos(this);
        lastAppliedSize = getSizeDp(this);
        lastAppliedPad = getPadDp(this);
        handler = new Handler(Looper.getMainLooper());
        handler.post(tick);
    }

    /** v1.0.24: re-add the QR card so it sits ABOVE the fullscreen video
     * overlay (same TYPE_APPLICATION_OVERLAY windows stack in add order;
     * the video window is added later, so without this the video would
     * cover the QR). Called by PlayerService right after adding the video
     * window. Runs on this service's main handler; no-op when the card is
     * not added yet. */
    public void bringToFront() {
        if (handler == null) return;
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (!added || card == null || wm == null) return;
                    wm.removeView(card);
                    wm.addView(card, params);
                    StartupLog.log("QR noi: dua len tren video overlay");
                } catch (Throwable t) {
                    StartupLog.log("QR noi: dua len tren LOI: " + t);
                }
            }
        });
    }

    /** Low-priority foreground notification so the overlay survives (API 26+). */
    private void startForegroundQuiet() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                NotificationChannel ch = new NotificationChannel("karaoke-qr", "QR Karaoke",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Giữ mã QR nổi trên màn hình");
                nm.createNotificationChannel(ch);
                Notification n = new Notification.Builder(this, "karaoke-qr")
                        .setContentTitle("Karaoke YouTube")
                        .setContentText("Mã QR đang hiển thị")
                        .setSmallIcon(android.R.drawable.ic_dialog_info)
                        .build();
                startForeground(2, n);
            }
        } catch (Exception ignored) { }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            // A tick must never kill the app: any failure here only stops
            // the QR refresh, it is never worth a crash.
            try { tickOnce(); } catch (Throwable t) { StartupLog.log(QrOverlayService.this, "QR tick LOI: " + t); }
            if (handler != null) handler.postDelayed(this, POLL_MS);
        }
    };

    private void tickOnce() {
        refreshQr();
    }

    /** Pinggy URL only. Empty URL -> hidden. Never the LAN URL.
     * v1.0.18: the QR encodes the PANEL URL (publicUrl + "/panel") — the
     * bare root serves the transparent TV stage, which is a white blank
     * page on a phone browser. */
    private void refreshQr() {
        if (card == null) return;
        // v1.0.62: a settings change (panel Settings tab) applies at
        // once — a position change re-anchors to the chosen corner,
        // size/pad changes just resize. The tick runs every 1.5 s,
        // so this also covers changes made while the service was
        // restarting; applySettingsNow() makes it immediate.
        String p = getPos(this);
        int s = getSizeDp(this);
        int pd = getPadDp(this);
        if (!p.equals(lastAppliedPos) || s != lastAppliedSize || pd != lastAppliedPad) {
            boolean posChanged = !p.equals(lastAppliedPos);
            lastAppliedPos = p;
            lastAppliedSize = s;
            lastAppliedPad = pd;
            if (posChanged) anchored = true;
            applyPosition();
            applySize();
        }
        String url = "";
        PlayerService svc = PlayerService.getInstance();
        if (svc != null && svc.getTunnel() != null) url = svc.getTunnel().getPublicUrl();
        if (url == null) url = "";
        if (url.isEmpty()) {
            currentUrl = "";
            card.setVisibility(View.GONE);
            return;
        }
        url = url + "/panel";
        boolean isNew = !url.equals(currentUrl);
        if (isNew) {
            currentUrl = url;
            userHidden = false; // a fresh tunnel re-shows the QR
            Bitmap bmp = QrCode.bitmap(url, Math.max(512, dp(currentQrDp())));
            if (bmp != null) {
                qrView.setImageBitmap(bmp);
                StartupLog.log("QR noi: hien link " + url);
            }
            else { card.setVisibility(View.GONE); return; }
        }
        if (userHidden) { card.setVisibility(View.GONE); return; }
        card.setVisibility(View.VISIBLE);
        // v1.0.26: shrink while playing, or tap-toggled small. No scale
        // anymore — the QR is the chosen size normally, 3/4 of it
        // while shrunk.
        boolean shrink = isPlayingInForeground() || manualSmall;
        if (shrink != playingShrunk) {
            playingShrunk = shrink;
            applySize();
        }
    }

    /** Current QR size in dp: 3/4 of the chosen size while shrunk,
     * the chosen size otherwise (defaults 48 / 64). */
    private int currentQrDp() {
        return playingShrunk ? playingQrDp() : getSizeDp(this);
    }
    /** Playing size: 3/4 of the chosen size (64 -> 48). */
    private int playingQrDp() {
        return Math.max(16, Math.round(getSizeDp(this) * 3f / 4f));
    }
    /** Window gravity for a corner setting ("tl"/"tr"/"bl"/"br"). */
    private static int gravityFor(String pos) {
        if (POS_TL.equals(pos)) return Gravity.TOP | Gravity.START;
        if (POS_BL.equals(pos)) return Gravity.BOTTOM | Gravity.START;
        if (POS_BR.equals(pos)) return Gravity.BOTTOM | Gravity.END;
        return Gravity.TOP | Gravity.END; // "tr" + anything unknown
    }
    /** White-border side padding (dp) from settings. */
    private int padSideDp() { return getPadDp(this); }
    /** White-border bottom padding (dp): 1dp less than the sides,
     * so the default (4) is the old 3dp bottom — the default card
     * is pixel-identical to before. */
    private int padBottomDp() { return Math.max(0, getPadDp(this) - 1); }
    /** Put the card on the chosen corner (16dp margins). Only
     * meaningful while anchored (no drag yet). */
    private void applyPosition() {
        if (card == null) return;
        params.gravity = gravityFor(getPos(this));
        params.x = dp(MARGIN_DP);
        params.y = dp(MARGIN_DP);
    }

    /** v1.0.22: shrink only when the video is actually visible — the
     * activity is in the foreground AND the player state is playing
     * (st==1 in "st,pos,dur,w,h,f"). Null-safe, never throws.
     * v1.0.24: also shrink while the video plays on the service-owned
     * overlay over the home screen / other apps — the user's v1.0.22 ask
     * was "QR smaller while a video is playing", the video can now play
     * in the background too. Sizes: 48dp (v1.0.26: was 64dp). */
    private boolean isPlayingInForeground() {
        try {
            PlayerService svc0 = PlayerService.getInstance();
            if (svc0 != null && svc0.isVideoOverlayShown()) return true;
            if (!KaraokeActivity.isForeground) return false;
            PlayerService svc = PlayerService.getInstance();
            if (svc == null || svc.getPlayer() == null) return false;
            String st = svc.getPlayer().getState();
            return st != null && st.startsWith("1,");
        } catch (Throwable t) { return false; }
    }

    /** Resize the whole card (QR + padding together, Gathin ratio).
     * v1.0.26: no scale anymore — the QR is the chosen size normally,
     * 3/4 of it while shrunk (playing, or tap-toggled small);
     * padding/radius are the settings values either way. v1.0.33:
     * no label anymore. v1.0.62: size/padding/corner all come from
     * the panel settings; the defaults keep the old card. */
    private void applySize() {
        if (card == null) return;
        int qr = currentQrDp();
        int pad = padSideDp();
        card.setPadding(dp(pad), dp(pad),
                dp(pad), dp(padBottomDp()));
        GradientDrawable bg = (GradientDrawable) card.getBackground();
        if (bg != null) bg.setCornerRadius(dp(CARD_RADIUS_DP));
        LinearLayout.LayoutParams lp =
                (LinearLayout.LayoutParams) qrView.getLayoutParams();
        lp.width = dp(qr);
        lp.height = dp(qr);
        qrView.setLayoutParams(lp);
        int w = dp(qr + 2 * pad);
        params.width = w;
        // Measure the real card height (QR + padding) before placing it.
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = Math.max(card.getMeasuredHeight(), dp(qr));
        params.height = h;
        if (anchored) { // chosen corner, 16dp margins (v1.0.33)
            applyPosition();
        } else {
            clampPosition();
        }
        if (added) {
            try { wm.updateViewLayout(card, params); } catch (Exception ignored) { }
        }
        if (!currentUrl.isEmpty()) {
            Bitmap bmp = QrCode.bitmap(currentUrl, Math.max(512, dp(qr)));
            if (bmp != null) qrView.setImageBitmap(bmp);
        }
    }

    private void clampPosition() {
        if (params.x < 0) params.x = 0;
        if (params.y < 0) params.y = 0;
        if (params.x > screenW - params.width) params.x = Math.max(0, screenW - params.width);
        if (params.y > screenH - params.height) params.y = Math.max(0, screenH - params.height);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!isEnabled(this)) { stopSelf(); return START_NOT_STICKY; }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        instance = null; // v1.0.24
        if (handler != null) handler.removeCallbacks(tick);
        if (added && card != null) {
            try { wm.removeView(card); } catch (Exception ignored) { }
        }
        added = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
