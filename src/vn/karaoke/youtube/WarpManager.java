package vn.karaoke.youtube;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import com.wireguard.android.backend.BackendException;
import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;
import com.wireguard.crypto.KeyPair;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/**
 * v1.0.51: Cloudflare WARP (MIỄN PHÍ) cho mọi lưu lượng YouTube của app.
 *
 * Vấn đề: sau vài giờ dùng, YouTube chặn IP FPT của box (segment 403 —
 * đã chứng minh live 2026-11-29: URL segment gắn IP lúc mint, fetch
 * từ IP khác thì 403). WARP đổi IP ra ngoài thành IP của Cloudflare
 * (dùng chung, ít bị chặn, đổi được khi reconnect tunnel).
 *
 * Đăng ký: API không chính thức của 1.1.1.1 (kiểu wgcf) — POST
 * api.cloudflareclient.com/v0a4005/reg, keypair X25519 tự sinh trong
 * app (com.wireguard.crypto.KeyPair — pure Java, không thêm lib),
 * KHÔNG cần tài khoản Cloudflare, KHÔNG trả tiền. Đã VERIFY live từ
 * VM ngày 2026-11-29: POST v0a4005/reg → HTTP 200, account_type free,
 * peer bmXOC+.../engage.cloudflareclient.com:2408, v4 172.16.0.2;
 * PATCH warp_enabled=true → 200, GET xác nhận true. Version v0a4005
 * có thể hết hạn khi Cloudflare đổi client — nếu đăng ký trả 400/403
 * thì đổi theo bản 1.1.1.1 mới nhất (xem wgcf).
 *
 * Tunnel: wireguard-android tunnel 1.0.20230706 (GoBackend, userspace
 * wireguard-go, libwg-go.so armeabi-v7a) + VpnService. Chỉ route
 * traffic của CHÍNH app này (Config [Interface]
 * IncludedApplications = vn.karaoke.youtube → GoBackend gọi
 * builder.addAllowedApplication — phần còn lại của box không đổi).
 * GoBackend tự protect() socket UDP WireGuard của nó; socket JSch của
 * PinggyTunnel được protect() qua SocketFactory + protect lại khi
 * WARP bật lên (panel phải ở đường trực tiếp, không phụ thuộc WARP).
 * Ipv4FirstDns được giữ nguyên (vẫn ép IPv4 bên trong tunnel).
 *
 * Đồng ý VPN: người dùng bấm OK một lần trên hộp thoại hệ thống
 * (VpnService.prepare intent, KaraokeActivity mở từ onResume giống
 * luồng Accessibility v1.0.40). Từ chối → WARP tắt, app chạy như cũ
 * (IPv4 pinning là fallback).
 *
 * Đổi IP: tự reconnect tunnel khi gặp segment 403 (sau khi 3 lần
 * re-resolve hiện có đã thử xong — MesuPlayer gọi reconnectFor403),
 * + POST /api/warp (admin token) + nút "Đổi IP (WARP)" trên panel.
 *
 * v1.0.52 — TUNNEL CHẾT NGẦM (chứng minh live 2026-11-29 15:47–15:52):
 * user bấm OK trên dialog VPN, log ghi "tunnel UP / da bat (tunnel
 * len) / protect socket Pinggy: ok" — nhưng warpIp RỖNG suốt 5 phút,
 * player đóng băng ở 56s, /api/resolve/test treo 45s không trả gì,
 * KHÔNG có log mới nào sau đó (stall im lặng). Tắt WARP từ panel xong
 * mọi thứ sống lại ngay. Nguyên nhân: setState(UP) chỉ chứng minh
 * interface lên, không chứng minh egress chạy — handshake WireGuard
 * có thể không bao giờ xong mà GoBackend vẫn báo UP, và app tin nó:
 * mọi gọi mạng YouTube đi vào tunnel chết rồi treo theo, không có
 * fallback. Sửa ở 3 chỗ: (1) sau khi setState(UP), KIỂM CHỨNG egress
 * thật (probe api.ipify.org tối đa 3 lần, ~15s) — fail thì TỰ TẮT
 * WARP, quay lại IP trực tiếp, log "WARP chet, dung lai IP truc
 * tiep"; (2) watchdog 60s khi WARP đang bật — probe fail thì
 * reconnect 1 lần, fail nữa thì tự tắt + log; (3) warpUp chỉ true
 * khi egress đã được kiểm chứng (ifaceUp riêng cho interface).
 * Panel hiện lý do chết qua warpError (/api/state + /api/warp).
 *
 * Lưu trữ: account + key mã hóa AndroidKeyStore AES/GCM (cùng alias
 * "karaoke_yt_auth" với YouTubeAuth — cùng một key của app), prefs
 * "karaoke_warp", blob "warp_enc". KHÔNG log token/key bao giờ.
 */
public class WarpManager {

    // ---- registration API (verified live 2026-11-29) ----
    private static final String REG_BASE = "https://api.cloudflareclient.com/v0a4005";
    private static final String CF_CLIENT_VERSION = "a-6.30-3596";
    private static final String WARP_PEER_KEY = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=";
    private static final String WARP_ENDPOINT = "engage.cloudflareclient.com:2408";
    private static final String PACKAGE = "vn.karaoke.youtube";

    private static final String PREFS = "karaoke_warp";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_CONSENT_NEEDED = "consent_needed";
    private static final String KEY_BLOB = "warp_enc";
    private static final String KEY_LAST_RECONNECT = "last_reconnect_at";
    private static final String KEYSTORE_ALIAS = "karaoke_yt_auth";

    private static volatile WarpManager instance;

    private final Context appCtx;
    private volatile GoBackend backend;
    private final WarpTunnel tunnel = new WarpTunnel();
    private volatile boolean warpUp = false;
    /** v1.0.52: the WireGuard interface itself is UP (setState(UP)
     * returned) — distinct from warpUp, which additionally means
     * the egress was VERIFIED to carry traffic. stopTunnelSync
     * must bring the interface down even when verification failed
     * (warpUp never became true), or a dead interface would linger
     * and keep swallowing the app's packets. */
    private volatile boolean ifaceUp = false;
    private volatile String lastError = "";
    private volatile String egressIp = "";
    private volatile long lastReconnectAt = 0;
    private volatile boolean reconnecting = false;

    // v1.0.52: watchdog state — probed from PlayerService.watchdog
    // (every 10 s, main thread) but throttled to one probe per 60 s,
    // always on a background thread (a 5 s probe must never block
    // the main thread). A failed probe reconnects ONCE; a second
    // consecutive failure auto-disables WARP — the player and the
    // panel keep working on the direct IP instead of hanging on a
    // dead tunnel.
    private static final long WATCHDOG_PROBE_INTERVAL_MS = 60L * 1000;
    private volatile long lastWatchdogProbeMs = 0;
    private volatile boolean watchdogProbing = false;
    private volatile int watchdogFails = 0;
    private volatile boolean watchdogReconnectUsed = false;

    /** Tunnel impl — name must match [a-zA-Z0-9_=+.-]{1,15}. */
    private class WarpTunnel implements Tunnel {
        @Override public String getName() { return "warp"; }
        @Override public void onStateChange(State newState) {
            StartupLog.log("WARP: tunnel " + newState);
        }
    }

    public static synchronized WarpManager init(Context ctx) {
        if (instance == null) instance = new WarpManager(ctx.getApplicationContext());
        return instance;
    }

    /** Null before PlayerService.onCreate runs — callers must guard. */
    public static WarpManager get() { return instance; }

    private WarpManager(Context appCtx) {
        this.appCtx = appCtx;
        try {
            lastReconnectAt = prefs().getLong(KEY_LAST_RECONNECT, 0);
        } catch (Exception ignored) { }
    }

    private SharedPreferences prefs() {
        return appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------- public state (panel / MesuPlayer / Activity) ----------

    public boolean isEnabled() {
        try { return prefs().getBoolean(KEY_ENABLED, false); } catch (Exception e) { return false; }
    }

    public boolean isUp() { return warpUp; }

    public String egressIp() { return egressIp; }

    public String lastError() { return lastError; }

    /** "off" / "can dong y VPN" / "dang bat" / "dang chay" / "loi: ..." — for /api/state. */
    public String stateString() {
        if (!isEnabled()) return "off";
        if (warpUp) return "dang chay";
        if (consentNeeded()) return "can dong y VPN";
        if (reconnecting) return "dang bat";
        if (!lastError.isEmpty()) return "loi: " + lastError;
        return "dang bat";
    }

    public boolean consentNeeded() {
        try { return prefs().getBoolean(KEY_CONSENT_NEEDED, false); } catch (Exception e) { return false; }
    }

    private void setConsentNeeded(boolean v) {
        try { prefs().edit().putBoolean(KEY_CONSENT_NEEDED, v).apply(); } catch (Exception ignored) { }
    }

    /** Panel "Bật/Tắt WARP" — admin-gated at the route. Turning on
     * starts the tunnel (or marks consent-needed for the Activity to
     * show the system VPN dialog); turning off stops it. */
    public void setEnabled(boolean on) {
        try { prefs().edit().putBoolean(KEY_ENABLED, on).apply(); } catch (Exception ignored) { }
        if (on) {
            watchdogFails = 0;
            watchdogReconnectUsed = false;
            StartupLog.log("WARP: bat");
            LogUploader.send("WARP");
            startTunnelAsync(null);
        } else {
            setConsentNeeded(false);
            StartupLog.log("WARP: tat");
            LogUploader.send("WARP");
            stopTunnelAsync(null);
        }
    }

    /** User declined the system VPN dialog (or tapped "Để sau" twice) —
     * respect it: WARP off, no nagging until re-enabled from the panel. */
    public void onConsentDeclined() {
        setConsentNeeded(false);
        try { prefs().edit().putBoolean(KEY_ENABLED, false).apply(); } catch (Exception ignored) { }
        lastError = "user tu choi VPN";
        StartupLog.log("WARP: user tu choi VPN — tat WARP");
        LogUploader.send("WARP");
    }

    /** "Để sau" on the pre-dialog — defer to the next app launch
     * (PlayerService.onCreate re-marks consent-needed when enabled). */
    public void snoozeConsent() {
        setConsentNeeded(false);
        StartupLog.log("WARP: de sau (hoi lai lan mo app sau)");
    }

    /** Called from PlayerService.onCreate: if the user enabled WARP
     * but the tunnel is down and the system VPN permission is not
     * granted yet, mark consent-needed so KaraokeActivity.onResume
     * shows the dialog. If permission is already granted, start. */
    public void maybeStartOnBoot() {
        if (!isEnabled()) return;
        if (warpUp) return;
        try {
            if (VpnService.prepare(appCtx) != null) {
                setConsentNeeded(true);
                StartupLog.log("WARP: can dong y VPN tren TV");
            } else {
                startTunnelAsync(null);
            }
        } catch (Exception e) {
            lastError = String.valueOf(e.getMessage());
            StartupLog.log("WARP: khoi dong LOI: " + e);
        }
    }

    // ---------- tunnel control (background thread — setState blocks) ----------

    public void startTunnelAsync(final Runnable onDone) {
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = startTunnelSync();
                if (onDone != null) postMain(onDone);
            }
        }, "warp-start").start();
    }

    public void stopTunnelAsync(final Runnable onDone) {
        new Thread(new Runnable() {
            @Override public void run() {
                stopTunnelSync();
                if (onDone != null) postMain(onDone);
            }
        }, "warp-stop").start();
    }

    /** Reconnect (new egress IP) then run onDone on the MAIN thread —
     * used by the panel "Đổi IP (WARP)" and by MesuPlayer's 403 path.
     * onDone runs even when the reconnect fails (the caller then
     * re-resolves anyway — fresh URLs may work on the direct path if
     * the tunnel is down). */
    public void reconnectAsync(final Runnable onDone) {
        if (reconnecting) {
            if (onDone != null) postMain(onDone);
            return;
        }
        reconnecting = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    stopTunnelSync();
                    startTunnelSync();
                    lastReconnectAt = System.currentTimeMillis();
                    try { prefs().edit().putLong(KEY_LAST_RECONNECT, lastReconnectAt).apply(); } catch (Exception ignored) { }
                    StartupLog.log("WARP: da doi IP" + (egressIp.isEmpty() ? "" : " (" + egressIp + ")"));
                    LogUploader.send("WARP");
                } finally {
                    reconnecting = false;
                    if (onDone != null) postMain(onDone);
                }
            }
        }, "warp-reconnect").start();
    }

    /** MesuPlayer 403 hook: one reconnect per track (the caller owns
     * the per-track flag). Returns false at once when WARP is not the
     * active path — the caller falls through to the old paths. */
    public boolean reconnectFor403(Runnable onReconnected) {
        if (!isEnabled() || !warpUp) return false;
        reconnectAsync(onReconnected);
        return true;
    }

    /** v1.0.52: watchdog — called from PlayerService.watchdog (main
     * thread, every 10 s). Non-blocking: only schedules a probe
     * thread when 60 s have passed since the last one and the tunnel
     * is supposed to be up. A failed probe reconnects ONCE; a
     * second consecutive failure auto-disables WARP (see
     * autoDisableDead) — the player and the panel keep working on
     * the direct IP instead of hanging on a dead tunnel. */
    public void watchdogTick() {
        try {
            if (!isEnabled() || !warpUp) return;
            if (watchdogProbing) return;
            long now = System.currentTimeMillis();
            if (now - lastWatchdogProbeMs < WATCHDOG_PROBE_INTERVAL_MS) return;
            lastWatchdogProbeMs = now;
            watchdogProbing = true;
            new Thread(new Runnable() {
                @Override public void run() {
                    try { watchdogProbeOnce(); }
                    finally { watchdogProbing = false; }
                }
            }, "warp-watchdog").start();
        } catch (Exception ignored) { }
    }

    private void watchdogProbeOnce() {
        String ip = probeEgressIp();
        if (ip != null) {
            egressIp = ip;
            watchdogFails = 0;
            watchdogReconnectUsed = false;
            return;
        }
        watchdogFails++;
        StartupLog.log("WARP watchdog: egress chet (lan " + watchdogFails + ")");
        if (!watchdogReconnectUsed) {
            watchdogReconnectUsed = true;
            StartupLog.log("WARP watchdog: thu reconnect 1 lan");
            reconnectAsync(new Runnable() {
                @Override public void run() {
                    // The reconnect runs on the MAIN thread here
                    // (reconnectAsync posts onDone there) — never
                    // probe from it; the re-check goes on its own
                    // background thread. startTunnelSync verifies the
                    // egress itself; a dead reconnect auto-disables
                    // there, so isEnabled()==false means it is over.
                    new Thread(new Runnable() {
                        @Override public void run() {
                            if (!isEnabled()) return;
                            String ip2 = probeEgressIp();
                            if (ip2 != null) {
                                egressIp = ip2;
                                watchdogFails = 0;
                                watchdogReconnectUsed = false;
                                StartupLog.log("WARP watchdog: reconnect xong, IP " + ip2);
                            } else {
                                autoDisableDead("egress chet sau reconnect");
                            }
                        }
                    }, "warp-watchdog-recheck").start();
                }
            });
            return;
        }
        autoDisableDead("egress chet (watchdog)");
    }

    /** v1.0.52: the tunnel is dead (egress never answered, or died
     * mid-session and one reconnect did not revive it) — turn WARP
     * OFF by itself and fall back to the direct IP, so the player
     * and the panel keep working. The reason is kept in lastError()
     * and shown on the panel (warpError in /api/state). Called only
     * from background threads (warp-start / watchdog) — the tunnel
     * is stopped synchronously first, so the WARP log upload below
     * definitely goes out on the direct path. */
    private void autoDisableDead(String why) {
        stopTunnelSync();
        try { prefs().edit().putBoolean(KEY_ENABLED, false).apply(); } catch (Exception ignored) { }
        setConsentNeeded(false);
        lastError = why;
        watchdogFails = 0;
        watchdogReconnectUsed = false;
        StartupLog.log("WARP chet, dung lai IP truc tiep (" + why + ")");
        LogUploader.send("WARP");
    }

    private boolean startTunnelSync() {
        try {
            if (warpUp) return true;
            if (VpnService.prepare(appCtx) != null) {
                setConsentNeeded(true);
                lastError = "can dong y VPN";
                StartupLog.log("WARP: can dong y VPN tren TV (mo app de bam OK)");
                return false;
            }
            setConsentNeeded(false);
            JSONObject creds = loadCreds();
            if (creds == null) {
                creds = register();
                if (creds == null) {
                    lastError = "dang ky that bai";
                    StartupLog.log("WARP: dang ky that bai");
                    return false;
                }
            }
            Config config = buildConfig(creds);
            if (backend == null) backend = new GoBackend(appCtx);
            backend.setState(tunnel, Tunnel.State.UP, config);
            ifaceUp = true;
            protectPinggySocket();
            // v1.0.52: UP at the interface level is NOT proof — on
            // 2026-11-29 the tunnel reported UP while the egress was
            // dead, and every YouTube call then hung silently with
            // warpIp empty for 5+ min. Verify the egress really
            // answers before calling the tunnel up; a dead tunnel is
            // auto-disabled here, so no YouTube call ever hangs on it.
            String ip = verifyEgressSync();
            if (ip == null) {
                autoDisableDead("egress khong chay");
                return false;
            }
            egressIp = ip;
            warpUp = true;
            lastError = "";
            watchdogFails = 0;
            watchdogReconnectUsed = false;
            StartupLog.log("WARP: da bat (tunnel len, IP " + ip + ")");
            LogUploader.send("WARP");
            return true;
        } catch (BackendException e) {
            warpUp = false;
            lastError = "backend: " + e.getMessage();
            StartupLog.log("WARP: bat LOI: " + e);
            return false;
        } catch (Exception e) {
            warpUp = false;
            lastError = String.valueOf(e.getMessage());
            StartupLog.log("WARP: bat LOI: " + e);
            return false;
        }
    }

    private void stopTunnelSync() {
        try {
            if (backend != null && ifaceUp) {
                backend.setState(tunnel, Tunnel.State.DOWN, null);
            }
        } catch (Exception e) {
            StartupLog.log("WARP: tat LOI: " + e);
        } finally {
            warpUp = false;
            ifaceUp = false;
            egressIp = "";
        }
    }

    // ---------- config ----------

    private Config buildConfig(JSONObject c) throws Exception {
        String priv = c.optString("priv", "");
        String v4 = c.optString("v4", "172.16.0.2");
        String v6 = c.optString("v6", "");
        String peer = c.optString("peer", WARP_PEER_KEY);
        String endpoint = c.optString("endpoint", WARP_ENDPOINT);
        StringBuilder sb = new StringBuilder();
        sb.append("[Interface]\n");
        sb.append("PrivateKey = ").append(priv).append("\n");
        sb.append("Address = ").append(v4.contains("/") ? v4 : v4 + "/32").append("\n");
        if (!v6.isEmpty()) sb.append("Address = ").append(v6.contains("/") ? v6 : v6 + "/128").append("\n");
        sb.append("DNS = 1.1.1.1\n");
        sb.append("MTU = 1280\n");
        sb.append("IncludedApplications = ").append(PACKAGE).append("\n");
        sb.append("\n[Peer]\n");
        sb.append("PublicKey = ").append(peer).append("\n");
        sb.append("AllowedIPs = 0.0.0.0/0\n");
        sb.append("AllowedIPs = ::/0\n");
        sb.append("Endpoint = ").append(endpoint).append("\n");
        sb.append("PersistentKeepalive = 25\n");
        return Config.parse(new ByteArrayInputStream(sb.toString().getBytes(StandardCharsets.UTF_8)));
    }

    // ---------- registration (wgcf-style, verified live 2026-11-29) ----------

    private JSONObject register() {
        try {
            KeyPair kp = new KeyPair();
            String pub = kp.getPublicKey().toBase64();
            String priv = kp.getPrivateKey().toBase64();
            String installId = randomToken(22);
            String fcm = installId + ":APA91b" + randomToken(134);
            // ISO-8601 with +07:00 — the server accepted exactly this
            // shape in the live test (SimpleDateFormat XXX).
            SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US);
            String tos = df.format(new Date());
            JSONObject body = new JSONObject();
            body.put("key", pub);
            body.put("install_id", installId);
            body.put("fcm_token", fcm);
            body.put("tos", tos);
            body.put("model", "Android");
            body.put("serial_number", installId);
            body.put("locale", "en_US");
            body.put("type", "Android");
            JSONObject r = requestJson("POST", REG_BASE + "/reg", body.toString(), null);
            if (r == null) return null;
            String id = r.optString("id", "");
            String token = r.optString("token", "");
            if (id.isEmpty() || token.isEmpty()) {
                StartupLog.log("WARP: dang ky tra ve thieu id/token");
                return null;
            }
            // GET (verify) + PATCH warp_enabled=true — both verified live.
            JSONObject got = getJson(REG_BASE + "/reg/" + id, token);
            if (got == null) return null;
            JSONObject patch = new JSONObject();
            patch.put("warp_enabled", true);
            JSONObject patched = requestJson("PATCH", REG_BASE + "/reg/" + id, patch.toString(), token);
            if (patched == null) return null;
            JSONObject cfg = got.optJSONObject("config");
            JSONObject iface = cfg == null ? null : cfg.optJSONObject("interface");
            JSONObject addrs = iface == null ? null : iface.optJSONObject("addresses");
            org.json.JSONArray peers = cfg == null ? null : cfg.optJSONArray("peers");
            JSONObject peer0 = (peers != null && peers.length() > 0) ? peers.optJSONObject(0) : null;
            JSONObject ep = peer0 == null ? null : peer0.optJSONObject("endpoint");
            JSONObject creds = new JSONObject();
            creds.put("id", id);
            creds.put("token", token);
            creds.put("priv", priv);
            creds.put("pub", pub);
            creds.put("v4", addrs == null ? "172.16.0.2" : addrs.optString("v4", "172.16.0.2"));
            creds.put("v6", addrs == null ? "" : addrs.optString("v6", ""));
            creds.put("peer", peer0 == null ? WARP_PEER_KEY : peer0.optString("public_key", WARP_PEER_KEY));
            creds.put("endpoint", ep == null ? WARP_ENDPOINT : ep.optString("host", WARP_ENDPOINT));
            if (!storeCreds(creds)) {
                StartupLog.log("WARP: da dang ky nhung KHONG luu duoc (chi giu trong RAM)");
            }
            String type = got.optJSONObject("account") == null ? "?" : got.optJSONObject("account").optString("account_type", "?");
            StartupLog.log("WARP: da dang ky (" + type + ", mien phi)");
            return creds;
        } catch (Exception e) {
            StartupLog.log("WARP: dang ky LOI: " + e);
            return null;
        }
    }

    // ---------- encrypted storage (same Keystore AES/GCM as YouTubeAuth) ----------

    private JSONObject loadCreds() {
        try {
            String blob = prefs().getString(KEY_BLOB, null);
            if (blob == null || blob.isEmpty()) return null;
            String plain = decrypt(blob);
            if (plain == null || plain.isEmpty()) return null;
            JSONObject o = new JSONObject(plain);
            if (o.optString("priv", "").isEmpty()) return null;
            return o;
        } catch (Exception e) {
            StartupLog.log("WARP: doc thong tin da luu LOI: " + e);
            return null;
        }
    }

    private boolean storeCreds(JSONObject creds) {
        if (Build.VERSION.SDK_INT < 23) return false;
        try {
            String blob = encrypt(creds.toString());
            if (blob == null) return false;
            prefs().edit().putString(KEY_BLOB, blob).apply();
            return true;
        } catch (Exception e) {
            StartupLog.log("WARP: luu LOI: " + e);
            return false;
        }
    }

    private SecretKey getOrCreateKey() throws Exception {
        java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        java.security.Key key = ks.getKey(KEYSTORE_ALIAS, null);
        if (key instanceof SecretKey) return (SecretKey) key;
        KeyGenerator kg = KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new android.security.keystore.KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return kg.generateKey();
    }

    /** Base64( IV(12) || ciphertext+tag ) — same shape as YouTubeAuth. */
    private String encrypt(String plain) {
        try {
            SecretKey key = getOrCreateKey();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Exception e) {
            StartupLog.log("WARP: ma hoa LOI: " + e);
            return null;
        }
    }

    private String decrypt(String blob) {
        try {
            byte[] raw = Base64.decode(blob, Base64.DEFAULT);
            if (raw.length <= 12) return null;
            byte[] iv = new byte[12];
            byte[] ct = new byte[raw.length - 12];
            System.arraycopy(raw, 0, iv, 0, 12);
            System.arraycopy(raw, 12, ct, 0, ct.length);
            SecretKey key = getOrCreateKey();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- protect the Pinggy socket (direct path, not via WARP) ----------

    /** protect() a socket so its packets bypass the VPN. Best-effort,
     * never throws — the caller (Pinggy SocketFactory) must not fail
     * the SSH connect when the VPN is not up yet. */
    public boolean protectSocket(Socket s) {
        if (s == null) return false;
        try {
            VpnService svc = currentVpnService();
            if (svc == null) return false;
            return svc.protect(s);
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Re-protect the CURRENT Pinggy socket right after the tunnel
     * comes up (it was created before WARP existed, so its packets
     * would otherwise be routed into the tunnel — and the panel /
     * remote control would die with WARP). */
    public void protectPinggySocket() {
        try {
            PlayerService svc = PlayerService.getInstance();
            PinggyTunnel t = svc == null ? null : svc.getTunnel();
            Socket s = t == null ? null : t.getCurrentSocket();
            if (s != null && !s.isClosed()) {
                boolean ok = protectSocket(s);
                StartupLog.log("WARP: protect socket Pinggy: " + (ok ? "ok" : "khong duoc"));
            }
        } catch (Exception e) {
            StartupLog.log("WARP: protect Pinggy LOI: " + e);
        }
    }

    /** GoBackend keeps its running VpnService in a private static
     * future — there is no public accessor, so read it by reflection
     * (app class, not a platform hidden API). Null when the service
     * is not running yet. */
    private VpnService currentVpnService() {
        try {
            java.lang.reflect.Field f = GoBackend.class.getDeclaredField("vpnService");
            f.setAccessible(true);
            Object future = f.get(null);
            if (future == null) return null;
            java.lang.reflect.Method isDone = future.getClass().getMethod("isDone");
            Boolean done = (Boolean) isDone.invoke(future);
            if (done == null || !done) return null;
            java.lang.reflect.Method get = future.getClass().getMethod("get", long.class, java.util.concurrent.TimeUnit.class);
            Object svc = get.invoke(future, 0L, java.util.concurrent.TimeUnit.NANOSECONDS);
            return (VpnService) svc;
        } catch (Exception ignored) {
            return null;
        }
    }

    // ---------- helpers ----------

    /** v1.0.52: ONE egress probe — a tiny GET to api.ipify.org
     * through the tunnel (app traffic is routed into it). 5 s
     * connect + 5 s read. Returns the egress IP, or null when
     * nothing came back. Called ONLY from background threads
     * (tunnel start / watchdog) — never the main thread. */
    private String probeEgressIp() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://api.ipify.org").openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            if (c.getResponseCode() == 200) {
                InputStream in = c.getInputStream();
                StringBuilder sb = new StringBuilder();
                byte[] buf = new byte[64];
                int r;
                while ((r = in.read(buf)) != -1) sb.append(new String(buf, 0, r, "UTF-8"));
                String ip = sb.toString().trim();
                if (!ip.isEmpty() && ip.length() < 64) return ip;
            }
        } catch (Exception ignored) { }
        finally { if (c != null) c.disconnect(); }
        return null;
    }

    /** v1.0.52: verify the tunnel REALLY carries traffic —
     * GoBackend setState(UP) only proves the interface came up; on
     * 2026-11-29 the tunnel reported UP while the egress was dead,
     * and every YouTube call then hung silently with warpIp empty
     * for 5+ min. Up to 3 probes (~15 s total — the handshake
     * needs a few seconds after UP). Returns the egress IP on
     * success, null when the tunnel is dead. */
    private String verifyEgressSync() {
        for (int i = 0; i < 3; i++) {
            String ip = probeEgressIp();
            if (ip != null) return ip;
            StartupLog.log("WARP: kiem tra egress lan " + (i + 1) + "/3 khong co tra loi");
        }
        return null;
    }

    private JSONObject requestJson(String method, String urlStr, String body, String bearer) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod(method);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("User-Agent", "okhttp/3.12.1");
            c.setRequestProperty("CF-Client-Version", CF_CLIENT_VERSION);
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                StartupLog.log("WARP: " + method + " " + urlStr + " -> HTTP " + code);
                return null;
            }
            return new JSONObject(readAll(c));
        } catch (Exception e) {
            StartupLog.log("WARP: " + method + " LOI: " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private JSONObject getJson(String urlStr, String bearer) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "okhttp/3.12.1");
            c.setRequestProperty("CF-Client-Version", CF_CLIENT_VERSION);
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                StartupLog.log("WARP: GET " + urlStr + " -> HTTP " + code);
                return null;
            }
            return new JSONObject(readAll(c));
        } catch (Exception e) {
            StartupLog.log("WARP: GET LOI: " + e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String readAll(HttpURLConnection c) throws Exception {
        InputStream in = c.getInputStream();
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[2048];
        int r;
        while ((r = in.read(buf)) != -1) sb.append(new String(buf, 0, r, "UTF-8"));
        return sb.toString();
    }

    private static String randomToken(int len) {
        final String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        SecureRandom rnd = new SecureRandom();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append(chars.charAt(rnd.nextInt(chars.length())));
        return sb.toString();
    }

    private static void postMain(Runnable r) {
        try {
            new Handler(Looper.getMainLooper()).post(r);
        } catch (Exception e) {
            r.run();
        }
    }
}
