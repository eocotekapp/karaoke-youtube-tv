package vn.karaoke.youtube;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local HTTP control server on port 8792. ServerSocket + OkHttp +
 * org.json only. Both HTML pages are string constants (no assets folder).
 * Clean rewrite from the behaviour spec.
 *
 * Endpoints: /api/state /api/search /api/control /api/enqueue /api/playnow
 * /api/paste /api/channel /api/playlists /api/playlist /api/playlist-add
 * /api/playlist-create /api/playlist-delete /api/playlist-enqueue
 * /api/playlist-play /api/playlist-remove /api/pinggy /api/qr /stage /stream
 * v1.0.37: /api/fix (manual video fixes — refresh / force360 /
 * nextsource / restartplayer / restartapp). The v1.0.36 sign-in
 * endpoints (/api/auth/*, /api/subs*, /api/history) were REMOVED
 * at the user's ask; YouTubeAuth + resolveSignedIn() stay dormant
 * in the code so sign-in can be re-enabled later without a rebuild.
 * v1.0.40: /api/update/check (POST — trigger an immediate update check
 * from the panel) and /api/update/status (GET — version + update state).
 * The auto-install itself runs through UpdateChecker.promptInstall()
 * + AutoInstallService (AccessibilityService); see README v1.0.40.
 * v1.0.43: /api/auth/* is BACK, but ONLY for OAuth with the user's
 * OWN Google Cloud client (see YouTubeAuth): GET /api/auth/url
 * (Google auth URL + one-time CSRF state), GET /api/auth/callback
 * (Google redirects here with the code; the box exchanges it),
 * POST /api/auth/secret (store client_id/secret — masked, never
 * echoed/logged), POST /api/auth/signout. No password form exists
 * anywhere: the user signs in on Google's own page in his phone's
 * real browser, never in the panel, never on the TV.
 * The v1.0.36 TV-WebView sign-in (/api/auth/start) is NOT restored.
 * v1.0.61: /api/auth/device/* — OAuth device flow (RFC 8628) with
 * the user's OWN "TV and Limited Input devices" client (see
 * YouTubeAuth): POST /api/auth/device/start (user_code +
 * verification URL; the device_code NEVER leaves the box) and GET
 * /api/auth/device/status (poll until authorized/denied/expired).
 * No redirect URI, no secret on the device (the client secret lives
 * only in the user's Cloudflare Worker karaoke-auth), no per-TV
 * setup — any new TV signs in by typing the code at google.com/device. Both endpoints
 * stay open like /api/auth/url.
 * v1.0.46: POST /api/update/upload — direct APK upload over the
 * Pinggy tunnel (multipart field "apk" or raw octet-stream body,
 * max 50 MB). The file is validated (real APK, package
 * vn.karaoke.youtube, versionCode newer than this build) and then
 * installed through the normal UpdateChecker session flow — no
 * Vercel / Downloader / manual install for future updates. The
 * binary body is read straight off the socket (handle() reads
 * headers byte-wise now — a BufferedReader would swallow body
 * bytes into its buffer). SECURITY: unauthenticated, like the
 * rest of the panel — anyone who knows the tunnel URL could push
 * an APK; a panel password would close this (still undecided).
 * v1.0.48: the panel password EXISTS now — the Settings tab is
 * locked behind POST /api/admin/login (default password chosen by
 * the user, see AdminAuth) which mints a 24 h session token; the
 * panel sends it as header X-Admin-Token. The MUTATING settings
 * endpoints reject unauthenticated calls with 401: /api/auth/secret
 * (POST), /api/auth/signout, /api/pinggy/token (POST),
 * /api/pinggy, /api/overlay, /api/update, /api/update/check,
 * /api/update/upload, /api/fix, /api/quality (POST). Read-only
 * /api/state, /api/update/status, /api/auth/url,
 * /api/auth/device/start, /api/auth/device/status and the Google
 * /api/auth/callback stay open. NEW: /api/quality (GET/POST —
 * the "Chất lượng video" setting, default 1080p60) and
 * /api/admin/login. /api/state also gains the REAL playback
 * quality: videoQuality / videoWidth / videoHeight / videoFps
 * (from MesuPlayer) + videoQualityPref (the setting).
 */
public class RemoteServer {
    public static final int PORT = 8792;

    private final Context ctx;
    private final LibraryState library;
    private final MesuPlayer player;
    private final YoutubeApi api = new YoutubeApi();
    private PinggyTunnel tunnel;
    private PlayerService service;
    /** v1.0.48: admin sessions for the Settings password gate. */
    private final AdminAuth adminAuth;
    private ServerSocket server;
    private ExecutorService pool;
    private volatile boolean running = false;
    /** v1.0.53: /api/search + /api/channel/videos page with InnerTube
     * continuation tokens (self-contained — no server cache; the
     * panel sends the token each page returned until it comes back
     * empty). Replaces the v1.0.29 page-slice cache. */
    /** v1.0.49: /api/resolve/test rate limit — 1 call/second (a full-
     * ladder resolve costs several InnerTube calls). */
    private volatile long lastResolveTestMs = 0;
    private volatile int boundPort = -1;
    /** Port the server actually bound to (8792, or 8793-8795 if 8792 was busy). */
    public int getPort() { return boundPort > 0 ? boundPort : PORT; }
    public String stageUrl() { return "http://127.0.0.1:" + getPort() + "/stage"; }
    /** v1.0.43: OAuth CSRF states (state -> created ms, in-memory only).
     * One-time use, 10 min expiry. Guarded by sync on this. */
    private final Map<String, Long> oauthStates = new HashMap<>();
    /** v1.0.43: the two redirect URIs the user registers in his own
     * Google Cloud client (Web application type). The box picks the one
     * matching the Host the panel was opened on; the custom domain is
     * the default. */
    private static final String OAUTH_REDIRECT_CUSTOM = "https://karaoke.thiep-quan.online/api/auth/callback";
    private static final String OAUTH_REDIRECT_PINGGY = "https://oculdkcqgo.a.pinggy.link/api/auth/callback";

    public RemoteServer(Context ctx, LibraryState library, MesuPlayer player) {
        this.ctx = ctx.getApplicationContext();
        this.library = library;
        this.player = player;
        this.adminAuth = new AdminAuth(ctx);
    }
    public void setTunnel(PinggyTunnel t) { tunnel = t; }
    public void setService(PlayerService s) { service = s; }
    public boolean isRunning() { return running; }

    public synchronized void start() {
        if (running) return;
        running = true;
        pool = Executors.newCachedThreadPool();
        new Thread(new Runnable() {
            @Override public void run() {
            try {
                // Port 8792 may already be held (old service instance, Gathin
                // tvhome on the same box). Try 8792-8795 and remember the one
                // that bound, so the stage loads from the right port.
                for (int p = PORT; p < PORT + 4; p++) {
                    try { server = new ServerSocket(p); boundPort = p; break; }
                    catch (Exception e) { server = null; }
                }
                if (server == null) { running = false; StartupLog.log(ctx, "RemoteServer bind THAT BAI 8792-8795"); return; }
                StartupLog.log(ctx, "RemoteServer bind OK port=" + boundPort);
                while (running) {
                    final Socket s = server.accept();
                    pool.execute(new Runnable() {
                        @Override public void run() { handle(s); }
                    });
                }
            } catch (Exception e) { running = false; StartupLog.log(ctx, "RemoteServer thread chet: " + e); }
            }
        }, "remote-server").start();
    }

    public synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        if (pool != null) pool.shutdownNow();
    }

    public String localIp() {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            int ip = wm.getConnectionInfo().getIpAddress();
            return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "." + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
        } catch (Exception e) { return "127.0.0.1"; }
    }
    public String lanUrl() { return "http://" + localIp() + ":" + PORT; }

    // ---------- request handling ----------

    private void handle(Socket sock) {
        try {
            sock.setSoTimeout(30000);
            // v1.0.46: headers are read BYTE-WISE off the raw stream.
            // The old code wrapped the stream in a BufferedReader, which
            // silently swallows body bytes into its 8 KB buffer — fine
            // for text forms, fatal for a binary APK upload. Reading
            // byte-by-byte consumes exactly up to the end of headers, so
            // the body can then be read raw (upload) or as UTF-8 text
            // (every other route, behaviour unchanged).
            InputStream rawIn = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            String reqLine = readLineBytes(rawIn);
            if (reqLine == null || reqLine.isEmpty()) { sock.close(); return; }
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String rawPath = parts.length > 1 ? parts[1] : "/";
            Map<String, String> headers = new HashMap<>();
            String line;
            int contentLength = 0;
            while ((line = readLineBytes(rawIn)) != null && !line.isEmpty()) {
                int i = line.indexOf(':');
                if (i > 0) headers.put(line.substring(0, i).trim().toLowerCase(), line.substring(i + 1).trim());
                if (line.toLowerCase().startsWith("content-length:"))
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Exception ignored) { }
            }
            String path = rawPath.split("\\?")[0];
            // v1.0.46: direct APK upload — binary body, handled here,
            // never through the text route() below.
            if ("/api/update/upload".equals(path)) {
                if (!"POST".equalsIgnoreCase(method)) {
                    sendJsonCode(out, 400, "Bad Request",
                            new JSONObject().put("ok", false).put("error", "Chi nhan POST"));
                } else if (!requireAdmin(headers, out)) {
                    // 401 already answered inside requireAdmin.
                } else {
                    sock.setSoTimeout(120000); // a 50 MB upload over the tunnel can be slow
                    handleUpload(rawIn, headers, contentLength, out);
                }
                out.flush();
                sock.close();
                return;
            }
            String body = "";
            if (contentLength > 0) {
                byte[] buf = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = rawIn.read(buf, read, contentLength - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }
            Map<String, String> q = parseQuery(rawPath.contains("?") ? rawPath.substring(rawPath.indexOf('?') + 1) : "");
            if (!body.isEmpty()) {
                for (Map.Entry<String, String> e : parseQuery(body).entrySet()) q.putIfAbsent(e.getKey(), e.getValue());
            }
            route(method, path, q, headers, body, out);
            out.flush();
            sock.close();
        } catch (Exception e) {
            // v1.0.15: never die silently — try to answer with a 500 JSON body
            // so the caller (e.g. the phone panel) sees an error instead of a
            // connection that just closes with no response.
            try {
                OutputStream out2 = sock.getOutputStream();
                JSONObject err = new JSONObject();
                String msg = e.getMessage();
                err.put("error", msg == null ? e.toString() : msg);
                byte[] body = err.toString().getBytes("UTF-8");
                String head = "HTTP/1.1 500 OK\r\nContent-Type: application/json; charset=utf-8" +
                        "\r\nContent-Length: " + body.length +
                        "\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
                out2.write(head.getBytes("UTF-8"));
                out2.write(body);
                out2.flush();
            } catch (Exception ignored) { }
            try { sock.close(); } catch (Exception ignored) { }
        }
    }


    /** v1.0.46: read one CRLF-terminated line, byte by byte, from the
     * raw socket stream (null on EOF). No buffering — the bytes after
     * the header block must stay in the stream for the body read. */
    private static String readLineBytes(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bs = new java.io.ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bs.write(b);
        }
        if (b == -1 && bs.size() == 0) return null;
        return new String(bs.toByteArray(), StandardCharsets.UTF_8);
    }

    /** v1.0.46: JSON answer with an explicit HTTP status (sendJson is
     * always 200 — an upload failure must be a real 400). */
    private void sendJsonCode(OutputStream out, int code, String reason, JSONObject o) throws Exception {
        byte[] body = o.toString().getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: application/json; charset=utf-8" +
                "\r\nContent-Length: " + body.length +
                "\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
    }

    private void sendUploadError(OutputStream out, String msg) throws Exception {
        sendJsonCode(out, 400, "Bad Request",
                new JSONObject().put("ok", false).put("error", msg));
    }

    /** v1.0.46: byte-pattern search (multipart parsing has no
     * String to work on — the APK is binary). */
    private static int indexOfBytes(byte[] data, byte[] pat, int from) {
        outer:
        for (int i = from; i + pat.length <= data.length; i++) {
            for (int j = 0; j < pat.length; j++) {
                if (data[i + j] != pat[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** v1.0.46: pull the file out of a multipart/form-data body.
     * Returns the raw bytes of the part named "apk", or null when
     * there is no such part. Boundary collisions with the binary
     * are not a practical risk (browser boundaries are random). */
    private static byte[] extractMultipartApk(byte[] body, String boundary) {
        if (boundary == null || boundary.isEmpty()) return null;
        try {
            byte[] delim = ("--" + boundary).getBytes(StandardCharsets.UTF_8);
            byte[] nextDelim = ("\r\n--" + boundary).getBytes(StandardCharsets.UTF_8);
            byte[] hdrEnd = "\r\n\r\n".getBytes(StandardCharsets.UTF_8);
            int pos = 0;
            while (true) {
                int d = indexOfBytes(body, delim, pos);
                if (d < 0) return null;
                int after = d + delim.length;
                if (after + 1 < body.length && body[after] == '-' && body[after + 1] == '-') return null; // closing delimiter
                int hs = after;
                if (hs + 1 < body.length && body[hs] == '\r' && body[hs + 1] == '\n') hs += 2;
                int he = indexOfBytes(body, hdrEnd, hs);
                if (he < 0) return null;
                String partHeaders = new String(body, hs, he - hs, StandardCharsets.UTF_8);
                int dataStart = he + 4;
                int de = indexOfBytes(body, nextDelim, dataStart);
                if (de < 0) return null;
                if (partHeaders.contains("name=\"apk\"")) {
                    return Arrays.copyOfRange(body, dataStart, de);
                }
                pos = de + 2; // resume at the next delimiter
            }
        } catch (Exception e) { return null; }
    }

    /** v1.0.46: POST /api/update/upload — direct APK upload over the
     * Pinggy tunnel (fixed link), no Vercel / Downloader / manual
     * install for future updates. Accepts (a) multipart/form-data
     * with the file in field "apk" (what the panel sends and what
     * curl -F sends) and (b) a raw body with Content-Type
     * application/octet-stream (curl --data-binary). Max 50 MB —
     * the whole body is held in memory once, bounded by that cap
     * (a 2.8 MB APK is the normal case). The file is validated
     * (real APK, package vn.karaoke.youtube, versionCode newer than
     * this build) BEFORE any answer: on failure the file is deleted
     * and the caller gets HTTP 400 {"ok":false,"error":"..."}. On
     * success the JSON answer goes out FIRST and the install starts
     * on a background thread through the normal UpdateChecker
     * session flow (v1.0.45 fixed). Steps/errors land in the same
     * prefs as lastUpdateStep/lastUpdateError, so /api/update/status
     * shows the upload ("upload-received" / "upload-invalid"). */
    private void handleUpload(InputStream in, Map<String, String> headers, int contentLength, OutputStream out) throws Exception {
        final long MAX_UPLOAD = 50L * 1024 * 1024;
        UpdateChecker u = service == null ? null : service.getUpdateChecker();
        if (u == null) {
            sendUploadError(out, "Service chưa sẵn sàng");
            return;
        }
        if (contentLength <= 0) { sendUploadError(out, "Không có file (body rỗng)"); return; }
        if (contentLength > MAX_UPLOAD) { sendUploadError(out, "File quá lớn (tối đa 50 MB)"); return; }
        byte[] raw = new byte[contentLength];
        int read = 0;
        while (read < contentLength) {
            int n = in.read(raw, read, contentLength - read);
            if (n < 0) break;
            read += n;
        }
        if (read < contentLength) {
            sendUploadError(out, "Tải file chưa xong (chỉ nhận được " + read + "/" + contentLength + " byte)");
            return;
        }
        String ct = headers.get("content-type");
        byte[] apkBytes = raw;
        if (ct != null && ct.toLowerCase().startsWith("multipart/form-data")) {
            String boundary = null;
            int bi = ct.toLowerCase().indexOf("boundary=");
            if (bi >= 0) {
                boundary = ct.substring(bi + 9).trim();
                if (boundary.startsWith("\"") && boundary.endsWith("\"") && boundary.length() > 1)
                    boundary = boundary.substring(1, boundary.length() - 1);
                int sc = boundary.indexOf(';');
                if (sc >= 0) boundary = boundary.substring(0, sc).trim();
            }
            apkBytes = extractMultipartApk(raw, boundary);
            if (apkBytes == null) {
                sendUploadError(out, "Không thấy file apk trong form (field 'apk')");
                return;
            }
        }
        if (apkBytes.length == 0) { sendUploadError(out, "File rỗng"); return; }
        File tmp = new File(ctx.getCacheDir(), "update-upload.apk");
        try {
            FileOutputStream os = new FileOutputStream(tmp);
            os.write(apkBytes);
            os.close();
        } catch (Exception e) {
            sendUploadError(out, "Không lưu được file: " + e.getMessage());
            return;
        }
        // Validate BEFORE answering: real APK, this app's package,
        // versionCode newer than the running build. Anything else is
        // deleted and never installed.
        PackageManager pm = ctx.getPackageManager();
        PackageInfo info = null;
        try { info = pm.getPackageArchiveInfo(tmp.getAbsolutePath(), 0); } catch (Exception ignored) { }
        int own = UpdateChecker.ownVersionCode(ctx);
        String err = null;
        if (info == null) err = "Không phải file APK hợp lệ";
        else if (!"vn.karaoke.youtube".equals(info.packageName)) err = "Sai package (cần vn.karaoke.youtube)";
        else if (info.versionCode <= own) err = "Bản " + info.versionCode + " không mới hơn bản đang chạy (" + own + ")";
        if (err != null) {
            try { tmp.delete(); } catch (Exception ignored) { }
            UpdateChecker.recordStep(ctx, "upload-invalid", err);
            StartupLog.log(ctx, "Cap nhat: file upload KHONG hop le: " + err);
            sendUploadError(out, err);
            return;
        }
        int code = info.versionCode;
        String name = info.versionName == null ? "" : info.versionName;
        JSONObject o = new JSONObject();
        o.put("ok", true).put("versionCode", code).put("versionName", name).put("bytes", apkBytes.length);
        sendJson(out, o);
        out.flush();
        UpdateChecker.recordStep(ctx, "upload-received", "");
        StartupLog.log(ctx, "Cap nhat: nhan file upload " + apkBytes.length + " byte (vc" + code + ")");
        final File f = tmp;
        final int vc = code;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    UpdateChecker uu = service == null ? null : service.getUpdateChecker();
                    if (uu != null) uu.installUploadedApk(f, vc);
                } catch (Throwable ignored) { }
            }
        }, "update-upload-install").start();
    }

    private Map<String, String> parseQuery(String s) {
        Map<String, String> m = new HashMap<>();
        if (s == null || s.isEmpty()) return m;
        for (String pair : s.split("&")) {
            int i = pair.indexOf('=');
            try {
                if (i > 0) m.put(URLDecoder.decode(pair.substring(0, i), "UTF-8"),
                        URLDecoder.decode(pair.substring(i + 1), "UTF-8"));
                else if (!pair.isEmpty()) m.put(URLDecoder.decode(pair, "UTF-8"), "");
            } catch (Exception ignored) { }
        }
        return m;
    }

    private void send(OutputStream out, int code, String contentType, byte[] body) throws Exception {
        String head = "HTTP/1.1 " + code + " OK\r\nContent-Type: " + contentType +
                "\r\nContent-Length: " + body.length +
                "\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(body);
    }
    private void sendJson(OutputStream out, JSONObject o) throws Exception {
        send(out, 200, "application/json; charset=utf-8", o.toString().getBytes("UTF-8"));
    }
    /** v1.0.48: Settings mutations need a valid admin session token
     * (header X-Admin-Token, minted by POST /api/admin/login).
     * Answers 401 and returns false when the token is missing or
     * expired; returns true when the call may proceed. Never logs
     * the token. Header names arrive lower-cased (see handle()). */
    private boolean requireAdmin(Map<String, String> headers, OutputStream out) throws Exception {
        String t = headers == null ? null : headers.get("x-admin-token");
        if (t != null && adminAuth.isValid(t)) return true;
        sendJsonCode(out, 401, "Unauthorized",
                new JSONObject().put("ok", false).put("error", "Cần đăng nhập quản trị"));
        return false;
    }

    private void sendHtml(OutputStream out, String html) throws Exception {
        send(out, 200, "text/html; charset=utf-8", html.getBytes("UTF-8"));
    }

    /** v1.0.15: each field is guarded on its own — one bad field can never
     * blank the whole state again (before, a single exception anywhere made
     * stateJson() return {} and the phone panel looked dead). */
    private JSONObject stateJson() {
        JSONObject o = new JSONObject();
        try { o.put("player", player.getState()); } catch (Exception e) { safePut(o, "player", "-1,0,0,0,0,"); }
        try { o.put("error", player.getLastError()); } catch (Exception e) { safePut(o, "error", ""); }
        try {
            LibraryState.Item cur = library.current();
            o.put("current", cur == null ? JSONObject.NULL : cur.toJson());
        } catch (Exception e) { safePut(o, "current", JSONObject.NULL); }
        try {
            JSONArray q = new JSONArray();
            for (LibraryState.Item it : library.queue) q.put(it.toJson());
            o.put("queue", q);
        } catch (Exception e) { safePut(o, "queue", new JSONArray()); }
        try { o.put("currentIndex", library.currentIndex); } catch (Exception e) { safePut(o, "currentIndex", 0); }
        // v1.0.29: the fields the real Gathin panel's refresh() reads.
        // player.getState() is "st,pos,dur,w,h,f" (pos/dur in MILLISECONDS);
        // the panel wants seconds. playing = st==1. Volume comes from the
        // last setVolume() (MesuPlayer tracks it — ExoPlayer has no getter).
        try {
            String st = player.getState();
            String[] sp = st.split(",");
            int code = 0; long pos = 0, dur = 0;
            try { code = Integer.parseInt(sp[0]); } catch (Exception ignored) { }
            try { pos = Long.parseLong(sp[1]); } catch (Exception ignored) { }
            try { dur = Long.parseLong(sp[2]); } catch (Exception ignored) { }
            o.put("playing", code == 1);
            o.put("position", pos / 1000);
            o.put("duration", dur / 1000);
        } catch (Exception e) {
            safePut(o, "playing", false); safePut(o, "position", 0); safePut(o, "duration", 0);
        }
        try { o.put("volume", player.getVolumePercent()); } catch (Exception e) { safePut(o, "volume", 100); }
        try { o.put("sleepLeft", service == null ? 0 : service.sleepMinutesLeft()); } catch (Exception e) { safePut(o, "sleepLeft", 0); }
        try { o.put("index", library.currentIndex); } catch (Exception e) { safePut(o, "index", 0); }
        try { o.put("lanUrl", lanUrl()); } catch (Exception e) { safePut(o, "lanUrl", ""); }
        try { o.put("pinggyUrl", tunnel == null ? "" : tunnel.getPublicUrl()); } catch (Exception e) { safePut(o, "pinggyUrl", ""); }
        try { o.put("pinggyState", tunnel == null ? "off" : tunnel.getState()); } catch (Exception e) { safePut(o, "pinggyState", "off"); }
        try { o.put("pinggyEnabled", tunnel != null && tunnel.isEnabled()); } catch (Exception e) { safePut(o, "pinggyEnabled", false); }
        // v1.0.39: Pro tier flag ONLY — never the token value.
        try { o.put("pinggyPro", tunnel != null && tunnel.hasProToken()); } catch (Exception e) { safePut(o, "pinggyPro", false); }
        // v1.0.51: Cloudflare WARP status for the panel Settings tab.
        // Never a token or key — only booleans + the egress IP.
        // v1.0.52: warpError — the reason WARP auto-disabled itself
        // ("egress khong chay" etc.), so the panel can say WHY the
        // tunnel is off instead of just showing "off".
        try {
            WarpManager w = WarpManager.get();
            o.put("warpEnabled", w != null && w.isEnabled());
            o.put("warpState", w == null ? "off" : w.stateString());
            o.put("warpIp", w == null ? "" : w.egressIp());
            o.put("warpError", w == null ? "" : w.lastError());
        } catch (Exception e) {
            safePut(o, "warpEnabled", false); safePut(o, "warpState", "off"); safePut(o, "warpIp", "");
            safePut(o, "warpError", "");
        }
        try { o.put("sleepMinutesLeft", service == null ? 0 : service.sleepMinutesLeft()); } catch (Exception e) { safePut(o, "sleepMinutesLeft", 0); }
        // v1.0.27: self-update status for the panel (one row + toggle).
        try {
            UpdateChecker u = service == null ? null : service.getUpdateChecker();
            o.put("autoUpdate", u == null ? UpdateChecker.isAutoUpdateEnabled(ctx) : u.isAutoUpdate());
            o.put("updateAvailable", u != null && u.isAvailable());
            o.put("updateVersion", u == null ? "" : u.getRemoteVersionName());
            o.put("updateState", u == null ? "none" : u.getState());
            // v1.0.45: last update step / error (persistent).
            o.put("lastUpdateStep", UpdateChecker.lastStep(ctx));
            o.put("lastUpdateError", UpdateChecker.lastError(ctx));
            o.put("lastUpdateAt", UpdateChecker.lastAt(ctx));
        } catch (Exception e) {
            safePut(o, "autoUpdate", true); safePut(o, "updateAvailable", false);
            safePut(o, "updateVersion", ""); safePut(o, "updateState", "none");
        }
        // v1.0.43: YouTube OAuth status for the panel "Tài khoản YouTube"
        // card. Never a token or secret — only booleans + the account
        // email (shown in the panel anyway).
        try {
            YouTubeAuth a = YouTubeAuth.getInstance();
            o.put("authSignedIn", a.isSignedIn());
            o.put("authAccount", a.authAccount());
            o.put("authSource", a.sessionSourceName());
            o.put("authExpired", a.isAuthExpired());
            o.put("authHasClient", a.hasOAuthClient());
        } catch (Exception e) {
            safePut(o, "authSignedIn", false); safePut(o, "authAccount", "");
            safePut(o, "authSource", "none"); safePut(o, "authExpired", false);
            safePut(o, "authHasClient", false);
        }
        // v1.0.48: REAL playback quality (what is actually on screen,
        // not the setting) + the quality setting itself. videoQuality
        // is e.g. "1080p60" / "720p" / "" when nothing is playing.
        try { o.put("videoQuality", player.getVideoQuality()); } catch (Exception e) { safePut(o, "videoQuality", ""); }
        try { o.put("videoWidth", player.getVideoWidth()); } catch (Exception e) { safePut(o, "videoWidth", 0); }
        try { o.put("videoHeight", player.getVideoHeight()); } catch (Exception e) { safePut(o, "videoHeight", 0); }
        try { o.put("videoFps", player.getVideoFps()); } catch (Exception e) { safePut(o, "videoFps", 0); }
        try { o.put("videoQualityPref", VideoQuality.get(ctx)); } catch (Exception e) { safePut(o, "videoQualityPref", VideoQuality.DEFAULT); }
        // v1.0.62: floating-QR settings (panel Settings tab init).
        try { o.put("qrPos", QrOverlayService.getPos(ctx)); } catch (Exception e) { safePut(o, "qrPos", "tr"); }
        try { o.put("qrSize", QrOverlayService.getSizeDp(ctx)); } catch (Exception e) { safePut(o, "qrSize", 64); }
        try { o.put("qrPad", QrOverlayService.getPadDp(ctx)); } catch (Exception e) { safePut(o, "qrPad", 4); }
        return o;
    }

    /** Best-effort put — never throws, so stateJson() always returns a full object. */
    private static void safePut(JSONObject o, String key, Object value) {
        try { o.put(key, value); } catch (Exception ignored) { }
    }

    /** v1.0.43: pick the OAuth redirect URI by the Host the panel was
     * opened on. The custom domain is the default (LAN opens and
     * unknown hosts fall back to it — the redirect still reaches the
     * box over the tunnel either way). */
    private String oauthRedirectUri(Map<String, String> headers) {
        String host = headers.get("host");
        if (host != null) {
            int ci = host.indexOf(':');
            if (ci > 0) host = host.substring(0, ci);
            if ("karaoke.thiep-quan.online".equals(host)) return OAUTH_REDIRECT_CUSTOM;
            if (host.endsWith(".a.pinggy.link")) return "https://" + host + "/api/auth/callback";
        }
        return OAUTH_REDIRECT_CUSTOM;
    }

    /** v1.0.44: privacy policy page for the OAuth consent screen —
     * Google requires a privacy policy URL to publish the app to
     * Production, and the URL points here (served by the box itself
     * over the Pinggy tunnel). Small, self-contained, no external
     * resources, no tracking of any kind. */
    private static final String PRIVACY_HTML =
            "<!DOCTYPE html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>Chính sách bảo mật — Karaoke YouTube</title>"
            + "<style>body{background:#0b0b10;color:#f2f2f7;font-family:system-ui,sans-serif;"
            + "max-width:640px;margin:0 auto;padding:32px 16px;line-height:1.6}"
            + "h1{font-size:22px}h2{font-size:17px;margin-top:28px}a{color:#7dd3fc}</style>"
            + "</head><body><h1>Chính sách bảo mật — Karaoke YouTube</h1>"
            + "<p>Ứng dụng này là điều khiển từ xa / trình phát nhạc karaoke cá nhân, "
            + "chạy trên TV box của chính bạn. Ứng dụng chỉ phục vụ bạn và gia đình bạn.</p>"
            + "<h2>Đăng nhập YouTube</h2>"
            + "<p>Khi bạn đăng nhập YouTube bằng tài khoản Google của mình, mã truy cập "
            + "(access token) và mã làm mới (refresh token) được lưu mã hoá chỉ trên "
            + "chính TV box của bạn và không gửi cho bất kỳ ai khác. Thông tin Client ID / "
            + "Client Secret của Google Cloud cũng chỉ lưu trên TV box của bạn.</p>"
            + "<h2>Ứng dụng giao tiếp với ai</h2>"
            + "<p>Ứng dụng chỉ liên hệ với YouTube và Google để phát video và đăng nhập. "
            + "Không có quảng cáo, không có phân tích hành vi, không thu thập, không bán "
            + "và không chia sẻ dữ liệu của bạn với bất kỳ bên thứ ba nào.</p>"
            + "<h2>Liên hệ</h2>"
            + "<p>Mọi thắc mắc xin liên hệ: <a href=\"mailto:tracthong009@gmail.com\">"
            + "tracthong009@gmail.com</a>.</p>"
            + "</body></html>";

    /** v1.0.43: minimal HTML escaping for the callback pages. */
    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** v1.0.43: the small result page /api/auth/callback answers —
     * auto-redirects back to /panel after 2 s. */
    private static String authDoneHtml(String title, String msg) {
        return "<!DOCTYPE html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta http-equiv=\"refresh\" content=\"2;url=/panel\"><title>" + escHtml(title) + "</title>"
                + "<style>body{background:#0b0b10;color:#f2f2f7;font-family:system-ui,sans-serif;"
                + "padding:32px 16px;text-align:center}h2{font-size:20px}a{color:#7dd3fc}</style>"
                + "</head><body><h2>" + escHtml(title) + "</h2><p>" + escHtml(msg) + "</p>"
                + "<p><a href=\"/panel\">Quay lại bảng điều khiển</a></p></body></html>";
    }

    /** Build an Item from request params. The real Gathin panel POSTs the
     * whole item as form fields: id/title/artist/thumb/duration (SECONDS).
     * The old simplified panel used channel/durationMs — accept both. */
    private LibraryState.Item itemFromParams(Map<String, String> q) {
        String id = q.get("id");
        if (id == null || id.isEmpty()) id = YoutubeApi.extractId(q.get("url"));
        if (id == null || id.isEmpty()) id = YoutubeApi.extractId(q.get("q"));
        if (id == null) return null;
        String channel = q.get("channel");
        if (channel == null || channel.isEmpty()) channel = q.get("artist");
        long dur = 0;
        try {
            String dms = q.get("durationMs");
            if (dms != null) dur = Long.parseLong(dms);
            else if (q.get("duration") != null) dur = Long.parseLong(q.get("duration")) * 1000;
        } catch (Exception ignored) { }
        String thumb = q.get("thumb");
        return new LibraryState.Item(id, q.get("title"), channel, dur, thumb);
    }

    /** Resolve a playlist by the Gathin panel's "playlist" param (stable id),
     * falling back to the "name" param the old panel used. "new" is NOT a
     * playlist — it means create (handled by the caller). */
    private LibraryState.Playlist resolvePlaylistParam(Map<String, String> q) {
        String pid = q.get("playlist");
        if (pid != null && !pid.isEmpty() && !"new".equals(pid)) {
            LibraryState.Playlist pl = library.findPlaylistById(pid);
            if (pl != null) return pl;
        }
        String name = q.get("name");
        if (name != null && !name.isEmpty()) return library.findPlaylistByName(name);
        if (pid != null && !pid.isEmpty() && !"new".equals(pid))
            return library.findPlaylistByName(pid); // tolerate an id-shaped name
        return null;
    }

    /** v1.0.26: route a player mutation through PlayerService.playerAction()
     * (the main-thread choke point). The service-null fallback is direct —
     * the same unreachable-in-practice pattern as playItem() (the service
     * is set before server.start()). Direct MesuPlayer mutations from the
     * HTTP layer were the bug: ExoPlayer throws "Player is accessed on the
     * wrong thread" when called from a pool thread (proven live 2026-11-28
     * 11:01 on /api/control?action=toggle and ?action=stop). */
    private void controlPause() { if (service != null) service.pausePlayer(); else player.pause(); }
    private void controlResume() { if (service != null) service.resumePlayer(); else player.resume(); }
    private void controlStop() { if (service != null) service.stopPlayer(); else player.stop(); }
    private void controlVolume(float v) { if (service != null) service.setPlayerVolume(v); else player.setVolume(v); }
    private void controlSeek(long ms) { if (service != null) service.seekPlayer(ms); else player.seekTo(ms); }

    private void playItem(LibraryState.Item it) {
        if (it == null) return;
        library.recordPlay(it);
        // v1.0.24 ROOT CAUSE: this used to call player.play() DIRECTLY,
        // bypassing PlayerService.playNow() entirely — so the v1.0.21
        // bring-to-front AND the v1.0.23 full-screen intent never fired
        // for ANY panel play (/api/playnow, /api/paste, next/prev, jump,
        // playlist): exit app -> choose video -> audio only, every time,
        // while the fixes sat unused in playNow(). playNow() is now the
        // true single choke point for every play start (it calls
        // player.play() itself + onStartedPlaying()). Direct play is kept
        // only as a defensive fallback when the service reference is null
        // (never in practice: PlayerService sets it before server.start()).
        if (service != null) {
            service.userPlayNow(it); // v1.0.38: manual play cancels any pending backoff wait
            return;
        }
        // Defensive fallback only (service is null): play directly.
        player.play(it.id, it.title == null ? "" : it.title);
    }

    private void route(String method, String path, Map<String, String> q,
                       Map<String, String> headers, String body, OutputStream out) throws Exception {
        switch (path) {
            case "/": sendHtml(out, PAGE); return; // v1.0.18: root serves the panel, not the bare stage (white page on phones)
            case "/stage": sendHtml(out, STAGE_HTML); return;
            case "/panel": sendHtml(out, PAGE); return;
            case "/privacy-policy": sendHtml(out, PRIVACY_HTML); return; // v1.0.44: OAuth consent screen privacy policy URL
            case "/api/state": sendJson(out, stateJson()); return;
            case "/api/auth/url": {
                // v1.0.43: start the OAuth flow — returns the Google auth
                // URL for the panel to open in the phone's REAL browser.
                // The state is one-time use, 10 min expiry, checked in
                // /api/auth/callback. No password is ever involved.
                JSONObject o = new JSONObject();
                YouTubeAuth a = YouTubeAuth.getInstance();
                if (!a.hasOAuthClient()) {
                    o.put("ok", false).put("message", "Chưa nhập Client ID/secret — dán vào ô bên dưới trước");
                    sendJson(out, o);
                    return;
                }
                String redirectUri = oauthRedirectUri(headers);
                String state = YouTubeAuth.randomState();
                synchronized (this) {
                    long now = System.currentTimeMillis();
                    java.util.Iterator<Map.Entry<String, Long>> it = oauthStates.entrySet().iterator();
                    while (it.hasNext()) { // prune expired states
                        if (now - it.next().getValue() > 10 * 60 * 1000) it.remove();
                    }
                    oauthStates.put(state, now);
                }
                String url = a.buildAuthUrl(redirectUri, state);
                if (url == null) {
                    o.put("ok", false).put("message", "Không tạo được link đăng nhập");
                } else {
                    o.put("ok", true).put("url", url);
                    StartupLog.log(ctx, "Dang nhap: bat dau oauth");
                }
                sendJson(out, o);
                return;
            }
            case "/api/auth/callback": {
                // v1.0.43: Google redirects here after the user signs in
                // on Google's own page. Validates the one-time state,
                // exchanges the code for tokens (client_secret stays on
                // the box), and answers a small HTML page that bounces
                // back to /panel after 2 s.
                String err = q.get("error");
                if (err != null && !err.isEmpty()) {
                    sendHtml(out, authDoneHtml("Đăng nhập thất bại",
                            "Google báo lỗi: " + escHtml(err) + ". Thử lại từ bảng điều khiển."));
                    return;
                }
                String code = q.get("code");
                String state = q.get("state");
                boolean stateOk = false;
                if (state != null && !state.isEmpty()) {
                    synchronized (this) {
                        Long created = oauthStates.remove(state);
                        stateOk = created != null
                                && System.currentTimeMillis() - created <= 10 * 60 * 1000;
                    }
                }
                if (!stateOk) {
                    sendHtml(out, authDoneHtml("Mã xác minh không hợp lệ",
                            "Link đăng nhập đã hết hạn hoặc đã dùng rồi — bấm \"Đăng nhập bằng Google\" lại từ bảng điều khiển."));
                    return;
                }
                if (code == null || code.isEmpty()) {
                    sendHtml(out, authDoneHtml("Đăng nhập thất bại",
                            "Google không trả mã về — thử lại từ bảng điều khiển."));
                    return;
                }
                String redirectUri = oauthRedirectUri(headers);
                boolean ok = YouTubeAuth.getInstance().finishOAuth(code, redirectUri);
                if (ok) {
                    sendHtml(out, authDoneHtml("Đã đăng nhập",
                            "Tài khoản YouTube đã gắn vào box — đang quay lại bảng điều khiển…"));
                } else {
                    sendHtml(out, authDoneHtml("Đăng nhập thất bại",
                            "Không đổi được mã lấy token — kiểm tra lại Client ID/secret trong bảng điều khiển rồi thử lại."));
                }
                return;
            }
            case "/api/auth/secret": {
                // v1.0.43: store the user's OWN OAuth client (Web type).
                // GET returns {hasClient} ONLY. POST {client_id,
                // client_secret} stores them encrypted on the box; empty
                // client_id clears them. The values are NEVER echoed
                // back, logged, or put in /api/state — same rule as the
                // Pinggy Pro token. Works without the panel field too.
                // v1.0.48: POST is a settings mutation — admin token required.
                if ("POST".equalsIgnoreCase(method) && !requireAdmin(headers, out)) return;
                YouTubeAuth a = YouTubeAuth.getInstance();
                if ("GET".equalsIgnoreCase(method)) {
                    sendJson(out, new JSONObject().put("hasClient", a.hasOAuthClient()));
                    return;
                }
                String cid = q.get("client_id");
                String csec = q.get("client_secret");
                if (cid == null) cid = "";
                if (csec == null) csec = "";
                JSONObject o = new JSONObject();
                if (cid.trim().isEmpty()) {
                    a.setOAuthClient("", "");
                    o.put("ok", true).put("message", "Đã xóa client OAuth");
                } else if (csec.trim().isEmpty()) {
                    o.put("ok", false).put("message", "Thiếu Client secret");
                } else {
                    a.setOAuthClient(cid, csec);
                    o.put("ok", true).put("message", "Đã lưu client OAuth — bấm \"Đăng nhập bằng Google\" để đăng nhập");
                }
                sendJson(out, o);
                return;
            }
            case "/api/auth/signout": {
                // v1.0.43: sign out — drops the session, deletes stored
                // tokens, revokes the OAuth grant at Google (best
                // effort). The client credentials are NOT cleared.
                // v1.0.48: settings mutation — admin token required.
                if (!requireAdmin(headers, out)) return;
                YouTubeAuth.getInstance().signOut();
                sendJson(out, new JSONObject().put("ok", true).put("message", "Đã đăng xuất tài khoản YouTube"));
                return;
            }
            case "/api/auth/device/start": {
                // v1.0.61: OAuth device flow (RFC 8628) with the user's
                // OWN "TV and Limited Input devices" client (public
                // client ID baked into the APK; the secret lives only
                // in the user's Cloudflare Worker, never on the device).
                // POST -> {ok:true, user_code, verification_url,
                // verification_url_complete, expires_in, interval}.
                // The device_code NEVER leaves the box — it is NOT in
                // any response. Open endpoint (sign-in initiation,
                // like /api/auth/url).
                if (!"POST".equalsIgnoreCase(method)) {
                    sendJson(out, new JSONObject().put("ok", false).put("message", "POST only"));
                    return;
                }
                JSONObject d = YouTubeAuth.getInstance().startDeviceFlow();
                JSONObject o = new JSONObject();
                if (d == null) {
                    o.put("ok", false).put("message", "Không lấy được mã TV — thử lại");
                } else {
                    o.put("ok", true);
                    o.put("user_code", d.optString("user_code", ""));
                    o.put("verification_url", d.optString("verification_url", ""));
                    o.put("verification_url_complete", d.optString("verification_url_complete", ""));
                    o.put("expires_in", d.optLong("expires_in", 1800));
                    o.put("interval", d.optLong("interval", 5));
                    StartupLog.log(ctx, "Dang nhap: bat dau device flow");
                }
                sendJson(out, o);
                return;
            }
            case "/api/auth/device/status": {
                // v1.0.61: poll the device flow — GET -> {status:
                // pending|authorized|denied|expired|error|none,
                // interval?, account?, error?}. The panel polls at
                // Google's interval until a terminal state. Open
                // endpoint.
                JSONObject d = YouTubeAuth.getInstance().pollDeviceFlow();
                JSONObject o = new JSONObject();
                o.put("status", d.optString("status", "error"));
                if (d.has("interval")) o.put("interval", d.optLong("interval", 5));
                if (d.has("account")) o.put("account", d.optString("account", ""));
                if (d.has("error")) o.put("error", d.optString("error", ""));
                sendJson(out, o);
                return;
            }
            case "/api/admin/login": {
                // v1.0.48: Settings password gate. POST {password} ->
                // {ok:true, token} (24 h session, see AdminAuth) or
                // {ok:false, error:"Sai mật khẩu"}. The password and
                // the token are NEVER logged or echoed anywhere else.
                // The panel keeps the token in sessionStorage and
                // sends it as header X-Admin-Token.
                JSONObject o = new JSONObject();
                String token = adminAuth.login(q.get("password"));
                if (token == null) {
                    o.put("ok", false).put("error", "Sai mật khẩu");
                } else {
                    o.put("ok", true).put("token", token);
                    StartupLog.log(ctx, "Quan tri: dang nhap cai dat");
                }
                sendJson(out, o);
                return;
            }
            case "/api/quality": {
                // v1.0.48: "Chất lượng video" setting (panel Settings).
                // GET returns {quality} (read-only, open). POST
                // {quality} validates, persists and applies it live
                // (track selector — HLS ABR re-selects without a
                // re-resolve); POST is a settings mutation, so it
                // needs the admin token. Values: auto, 144p, 240p,
                // 360p, 480p, 720p, 1080p, 1080p60 (default 1080p60),
                // 1440p, 1440p60 (v1.0.62: 2K, HLS adaptive only).
                if ("GET".equalsIgnoreCase(method)) {
                    sendJson(out, new JSONObject().put("quality", VideoQuality.get(ctx)));
                    return;
                }
                if (!requireAdmin(headers, out)) return;
                String qv = q.get("quality");
                JSONObject o = new JSONObject();
                if (!VideoQuality.isValid(qv)) {
                    o.put("ok", false).put("message", "Chất lượng không hợp lệ");
                } else {
                    if (service != null) service.applyQuality(qv);
                    else player.applyQuality(qv);
                    o.put("ok", true).put("quality", qv);
                    StartupLog.log(ctx, "Chat luong video: " + qv);
                }
                sendJson(out, o);
                return;
            }
            case "/api/qrsettings": {
                // v1.0.62: floating-QR settings (panel Settings tab).
                // GET returns {pos,size,pad} (read-only, open). POST
                // {pos,size,pad} validates, persists and applies it
                // live (QrOverlayService re-anchors/resizes at once);
                // POST is a settings mutation, so it needs the admin
                // token. Defaults: pos "tr" (top-right, as before),
                // size 64dp, pad 4dp. Missing fields keep their
                // current value; an out-of-range value rejects the
                // whole POST and nothing is persisted.
                if ("GET".equalsIgnoreCase(method)) {
                    sendJson(out, new JSONObject()
                            .put("pos", QrOverlayService.getPos(ctx))
                            .put("size", QrOverlayService.getSizeDp(ctx))
                            .put("pad", QrOverlayService.getPadDp(ctx)));
                    return;
                }
                if (!requireAdmin(headers, out)) return;
                String pos = q.get("pos");
                int size = -1, pad = -1;
                try { size = Integer.parseInt(q.get("size")); } catch (Exception ignored) { }
                try { pad = Integer.parseInt(q.get("pad")); } catch (Exception ignored) { }
                JSONObject o = new JSONObject();
                if (!QrOverlayService.set(ctx, pos, size, pad)) {
                    o.put("ok", false).put("message", "Cài đặt QR không hợp lệ");
                } else {
                    o.put("ok", true).put("pos", QrOverlayService.getPos(ctx))
                            .put("size", QrOverlayService.getSizeDp(ctx))
                            .put("pad", QrOverlayService.getPadDp(ctx));
                    StartupLog.log(ctx, "QR noi: vi tri " + QrOverlayService.getPos(ctx)
                            + " size " + QrOverlayService.getSizeDp(ctx)
                            + "dp vien " + QrOverlayService.getPadDp(ctx) + "dp");
                }
                sendJson(out, o);
                return;
            }
            case "/api/qr": {
                String u = q.get("u");
                if (u == null || u.isEmpty()) u = lanUrl();
                byte[] png = QrCode.png(u, 360);
                if (png == null) { send(out, 500, "text/plain", "qr failed".getBytes("UTF-8")); return; }
                send(out, 200, "image/png", png);
                return;
            }
            case "/api/search": {
                String query = q.get("q");
                if (query == null || query.isEmpty()) { sendJson(out, new JSONObject().put("ok", false).put("error", "empty query")); return; }
                // v1.0.53: mixed video + channel results, InnerTube
                // continuation paging (no server cache — the token is
                // self-contained). type=all|video|channel (default all).
                // continuation="" = page 1; the panel sends back the
                // token each page returned until it comes back empty.
                String type = q.get("type");
                if (type == null || (!"video".equals(type) && !"channel".equals(type))) type = "all";
                String cont = q.get("continuation");
                if (cont == null) cont = "";
                if (cont.isEmpty()) library.recordSearch(query);
                YoutubeApi.SearchPage sp;
                try {
                    sp = api.searchPage(query, type, cont);
                } catch (Exception e) {
                    sendJson(out, new JSONObject().put("ok", false).put("error", "Không tìm được: " + e.getMessage()));
                    return;
                }
                JSONArray arr = new JSONArray();
                for (JSONObject o : sp.items) arr.put(o);
                sendJson(out, new JSONObject().put("ok", true).put("results", arr)
                        .put("continuation", sp.continuation == null ? "" : sp.continuation)
                        .put("type", type));
                return;
            }
            case "/api/channel/videos": {
                // v1.0.53: videos of one channel, InnerTube continuation
                // paging (same token protocol as /api/search).
                String channelId = q.get("channelId");
                if (channelId == null) channelId = q.get("id");
                if (channelId == null || channelId.isEmpty()) { sendJson(out, new JSONObject().put("ok", false).put("error", "thieu channelId")); return; }
                String cont = q.get("continuation");
                if (cont == null) cont = "";
                YoutubeApi.ChannelPage cp;
                try {
                    cp = api.channelVideosPage(channelId, cont);
                } catch (Exception e) {
                    sendJson(out, new JSONObject().put("ok", false).put("error", "Không lấy được video của kênh: " + e.getMessage()));
                    return;
                }
                JSONArray arr = new JSONArray();
                for (YoutubeApi.Video v : cp.videos) arr.put(v.toJson());
                JSONObject ch = cp.channel != null ? cp.channel.toJson() : new JSONObject().put("id", channelId);
                sendJson(out, new JSONObject().put("ok", true).put("channel", ch).put("results", arr)
                        .put("continuation", cp.continuation == null ? "" : cp.continuation));
                return;
            }
            case "/api/control": {
                String action = q.get("action");
                if (action == null) action = q.get("a");
                if ("toggle".equals(action)) {
                    String st = player.getState();
                    if (st.startsWith("1,")) controlPause();
                    // v1.0.25: resuming from the panel clears a previous
                    // Back-dismiss so the overlay video shows again (the
                    // endCheck poll re-shows it within ~3 s).
                    else { controlResume(); if (service != null) service.clearVideoOverlayDismissed(); }
                } else if ("pause".equals(action)) controlPause();
                else if ("resume".equals(action) || "play".equals(action)) { controlResume(); if (service != null) service.clearVideoOverlayDismissed(); }
                else if ("next".equals(action)) { LibraryState.Item n = library.next(); playItem(n); }
                else if ("prev".equals(action)) { LibraryState.Item p = library.prev(); playItem(p); }
                else if ("stop".equals(action)) controlStop();
                else if ("volume".equals(action)) {
                    // v1.0.29: the Gathin panel posts value=0-100; the old
                    // panel used v= — accept both.
                    String vs = q.get("value");
                    if (vs == null) vs = q.get("v");
                    try { controlVolume(Float.parseFloat(vs) / 100f); } catch (Exception ignored) { }
                } else if ("seek".equals(action)) {
                    try { controlSeek(Long.parseLong(q.get("pos"))); } catch (Exception ignored) { }
                } else if ("sleep".equals(action)) {
                    try { if (service != null) service.setSleepMinutes(Integer.parseInt(q.get("minutes"))); } catch (Exception ignored) { }
                } else if ("remove".equals(action)) {
                    try { library.removeAt(Integer.parseInt(q.get("index"))); } catch (Exception ignored) { }
                } else if ("move".equals(action)) {
                    try { library.move(Integer.parseInt(q.get("from")), Integer.parseInt(q.get("to"))); } catch (Exception ignored) { }
                } else if ("jump".equals(action)) {
                    try { int i = Integer.parseInt(q.get("index")); library.jumpTo(i); playItem(library.current()); } catch (Exception ignored) { }
                } else if ("clear".equals(action)) { library.clearQueue(); controlStop(); }
                // v1.0.26: let the listener-updated state settle before
                // answering — setPlayWhenReady() notifies onIsPlayingChanged
                // asynchronously on the main thread, so without this the
                // reply could still show the old state code ("1" right
                // after a pause). 300 ms is plenty and the panel is
                // human-paced.
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                sendJson(out, stateJson());
                return;
            }
            case "/api/enqueue": {
                LibraryState.Item it = itemFromParams(q);
                if (it == null) { sendJson(out, new JSONObject().put("error", "no id")); return; }
                library.enqueue(it);
                sendJson(out, stateJson());
                return;
            }
            case "/api/playnow": {
                LibraryState.Item it = itemFromParams(q);
                if (it == null) { sendJson(out, new JSONObject().put("error", "no id")); return; }
                library.enqueueAtFront(it);
                playItem(it);
                sendJson(out, stateJson());
                return;
            }
            case "/api/paste": {
                String id = YoutubeApi.extractId(q.get("url"));
                if (id == null) id = YoutubeApi.extractId(q.get("q"));
                if (id == null) { sendJson(out, new JSONObject().put("ok", false).put("error", "Không phải link YouTube")); return; }
                // v1.0.29: the Gathin panel posts mode=now (play immediately)
                // or mode=queue, and reads s.ok && s.item.title for its note.
                String mode = q.get("mode");
                boolean playNow = "playnow".equals(mode) || "now".equals(mode);
                LibraryState.Item it;
                try {
                    JSONObject r = new JSONObject(new MesuResolver().resolve(id));
                    it = new LibraryState.Item(id,
                            r.optString("title", ""), r.optString("channel", ""), r.optLong("durationMs", 0));
                } catch (Exception e) {
                    sendJson(out, new JSONObject().put("ok", false).put("error", "Không lấy được video: " + e.getMessage()));
                    return;
                }
                if (playNow) { library.enqueueAtFront(it); playItem(it); }
                else library.enqueue(it);
                sendJson(out, new JSONObject().put("ok", true).put("item", it.toJson()));
                return;
            }
            case "/api/channel": {
                // v1: channel view is cut; the panel shows its
                // "Không lấy được video của kênh." message when ok is false.
                sendJson(out, new JSONObject().put("ok", false).put("error", "Kênh chưa hỗ trợ trong bản này"));
                return;
            }
            case "/api/playlists": {
                JSONArray arr = new JSONArray();
                for (LibraryState.Playlist pl : library.playlists) {
                    JSONObject p = new JSONObject();
                    p.put("id", pl.id);
                    p.put("name", pl.name);
                    p.put("count", pl.items.size());
                    JSONArray items = new JSONArray();
                    for (LibraryState.Item it : pl.items) items.put(it.toJson());
                    p.put("items", items);
                    arr.put(p);
                }
                sendJson(out, new JSONObject().put("ok", true).put("playlists", arr));
                return;
            }
            case "/api/playlist": {
                // v1.0.29: resolve by stable id (?id=) like the Gathin panel
                // sends; the name param still works for the old panel.
                LibraryState.Playlist found = null;
                if (q.get("id") != null) found = library.findPlaylistById(q.get("id"));
                if (found == null && q.get("name") != null) found = library.findPlaylistByName(q.get("name"));
                if (found == null) { sendJson(out, new JSONObject().put("ok", false).put("error", "Không thấy playlist")); return; }
                JSONArray items = new JSONArray();
                for (LibraryState.Item it : found.items) items.put(it.toJson());
                sendJson(out, new JSONObject().put("ok", true).put("name", found.name).put("items", items));
                return;
            }
            case "/api/playlist-create": {
                String name = q.get("name");
                if (name == null || name.isEmpty()) { sendJson(out, new JSONObject().put("ok", false).put("error", "Thiếu tên playlist")); return; }
                LibraryState.Playlist pl = library.getOrCreatePlaylist(name);
                sendJson(out, new JSONObject().put("ok", true).put("id", pl.id).put("name", pl.name));
                return;
            }
            case "/api/playlist-delete": {
                // v1.0.29: accept the stable id (playlist=) as well as name=.
                LibraryState.Playlist pl = resolvePlaylistParam(q);
                if (pl == null) { sendJson(out, new JSONObject().put("ok", false).put("error", "Không thấy playlist")); return; }
                library.deletePlaylistById(pl.id);
                sendJson(out, new JSONObject().put("ok", true));
                return;
            }
            case "/api/playlist-add": {
                // v1.0.29: the Gathin panel posts playlist=<id> (+ name only
                // when creating: playlist=new, name=<new name>) and the item
                // fields id/title/artist/thumb/duration. added counts only
                // items actually added (0 = already in the playlist).
                LibraryState.Item it = itemFromParams(q);
                if (it == null) { sendJson(out, new JSONObject().put("ok", false).put("error", "Thiếu video")); return; }
                LibraryState.Playlist pl = null;
                if ("new".equals(q.get("playlist"))) {
                    String name = q.get("name");
                    if (name == null || name.isEmpty()) { sendJson(out, new JSONObject().put("ok", false).put("error", "Thiếu tên playlist")); return; }
                    pl = library.getOrCreatePlaylist(name);
                } else {
                    pl = resolvePlaylistParam(q);
                    if (pl == null) {
                        String name = q.get("name");
                        if (name != null && !name.isEmpty()) pl = library.getOrCreatePlaylist(name);
                    }
                }
                if (pl == null) { sendJson(out, new JSONObject().put("ok", false).put("error", "Không thấy playlist")); return; }
                boolean added = library.playlistAdd(pl, it);
                sendJson(out, new JSONObject().put("ok", true).put("added", added ? 1 : 0).put("name", pl.name));
                return;
            }
            case "/api/playlist-remove": {
                // v1.0.29: remove by item id (playlist=<id>, id=<video id>);
                // the old name + index path still works.
                LibraryState.Playlist pl = resolvePlaylistParam(q);
                if (pl == null) { sendJson(out, new JSONObject().put("ok", false).put("error", "Không thấy playlist")); return; }
                boolean removed = false;
                String itemId = q.get("id");
                if (itemId != null && !itemId.isEmpty()) {
                    for (int i = 0; i < pl.items.size(); i++)
                        if (itemId.equals(pl.items.get(i).id)) { pl.items.remove(i); removed = true; break; }
                } else {
                    try { int idx = Integer.parseInt(q.get("index")); if (idx >= 0 && idx < pl.items.size()) { pl.items.remove(idx); removed = true; } } catch (Exception ignored) { }
                }
                if (removed) library.persist();
                sendJson(out, new JSONObject().put("ok", removed));
                return;
            }
            case "/api/playlist-enqueue": {
                LibraryState.Playlist pl = resolvePlaylistParam(q);
                if (pl == null || pl.items.isEmpty()) { sendJson(out, new JSONObject().put("ok", false).put("error", "Playlist đang trống")); return; }
                for (LibraryState.Item it : pl.items) library.enqueue(it);
                sendJson(out, new JSONObject().put("ok", true).put("count", pl.items.size()));
                return;
            }
            case "/api/playlist-play": {
                // v1.0.29: resolve by id; optional index (default 0).
                LibraryState.Playlist pl = resolvePlaylistParam(q);
                if (pl == null || pl.items.isEmpty()) { sendJson(out, new JSONObject().put("ok", false).put("error", "Playlist đang trống")); return; }
                int idx = 0;
                try { idx = Integer.parseInt(q.get("index")); } catch (Exception ignored) { }
                if (idx < 0 || idx >= pl.items.size()) idx = 0;
                library.clearQueue();
                for (LibraryState.Item it : pl.items) library.enqueue(it);
                library.jumpTo(idx);
                playItem(library.current());
                sendJson(out, new JSONObject().put("ok", true));
                return;
            }
            case "/api/pinggy": {
                // v1.0.48: settings mutation — admin token required.
                if (!requireAdmin(headers, out)) return;
                if (tunnel == null) { sendJson(out, new JSONObject().put("error", "no tunnel")); return; }
                String action = q.get("action");
                if ("enable".equals(action)) tunnel.setEnabled(true);
                else if ("disable".equals(action)) tunnel.setEnabled(false);
                else if ("auth".equals(action)) tunnel.setAuth(q.get("user"), q.get("pass"));
                else if ("restart".equals(action)) { tunnel.stop(); tunnel.start(); }
                JSONObject o = new JSONObject();
                o.put("url", tunnel.getPublicUrl());
                o.put("state", tunnel.getState());
                o.put("enabled", tunnel.isEnabled());
                sendJson(out, o);
                return;
            }
            case "/api/pinggy/token": {
                // v1.0.39: Pinggy Pro token — runtime-only, SharedPreferences.
                // GET returns {hasToken} ONLY, never the value. POST
                // {token} stores it (empty = clear, back to free tier),
                // restarts the tunnel, and answers {ok, message}. The
                // token is NEVER echoed back, logged, or put in
                // /api/state. Works without the panel field too (curl).
                // v1.0.48: POST is a settings mutation — admin token required.
                if (tunnel == null) { sendJson(out, new JSONObject().put("ok", false).put("message", "Tunnel chưa sẵn sàng")); return; }
                if ("POST".equalsIgnoreCase(method) && !requireAdmin(headers, out)) return;
                if ("GET".equalsIgnoreCase(method)) {
                    sendJson(out, new JSONObject().put("hasToken", tunnel.hasProToken()));
                    return;
                }
                String token = q.get("token");
                if (token == null) token = "";
                JSONObject o = new JSONObject();
                try {
                    tunnel.setProToken(token);
                    if (token.trim().isEmpty()) o.put("ok", true).put("message", "Đã xóa token Pro, dùng lại bản miễn phí");
                    else o.put("ok", true).put("message", "Đã lưu token Pro — đang kết nối lại, link cố định sẽ hiện sau vài giây");
                } catch (Exception e) {
                    o.put("ok", false).put("message", "Lỗi: " + e.getMessage());
                }
                sendJson(out, o);
                return;
            }
            case "/api/warp": {
                // v1.0.51: Cloudflare WARP (free) — all YouTube traffic
                // of this app goes through the WARP tunnel (new
                // Cloudflare egress IP when it reconnects). GET = status
                // (open, like /api/state). POST = settings mutation —
                // admin token required. Actions: enable / disable /
                // reconnect (new IP; the player re-resolves on it).
                WarpManager w = WarpManager.get();
                if ("GET".equalsIgnoreCase(method)) {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("enabled", w != null && w.isEnabled());
                    o.put("state", w == null ? "off" : w.stateString());
                    o.put("ip", w == null ? "" : w.egressIp());
                    o.put("needsConsent", w != null && w.consentNeeded());
                    o.put("error", w == null ? "" : w.lastError()); // v1.0.52: why WARP died
                    sendJson(out, o);
                    return;
                }
                if (!requireAdmin(headers, out)) return;
                if (w == null) { sendJson(out, new JSONObject().put("ok", false).put("message", "WARP chưa sẵn sàng")); return; }
                String action = q.get("action");
                JSONObject o = new JSONObject();
                if ("enable".equals(action)) {
                    w.setEnabled(true);
                    boolean needConsent = false;
                    try { needConsent = android.net.VpnService.prepare(ctx) != null; } catch (Exception ignored) { }
                    o.put("ok", true);
                    o.put("message", needConsent ? "Đã bật WARP — mở ứng dụng trên TV và bấm OK trên hộp thoại VPN" : "Đã bật WARP — đang kết nối…");
                    StartupLog.log(ctx, "WARP: bat (tu panel)");
                } else if ("disable".equals(action)) {
                    w.setEnabled(false);
                    o.put("ok", true).put("message", "Đã tắt WARP — dùng lại IP trực tiếp");
                    StartupLog.log(ctx, "WARP: tat (tu panel)");
                } else if ("reconnect".equals(action)) {
                    if (!w.isEnabled() || !w.isUp()) {
                        o.put("ok", false).put("message", "WARP chưa bật");
                    } else {
                        w.reconnectAsync(null);
                        o.put("ok", true).put("message", "Đang đổi IP (WARP) — video đang phát có thể giật vài giây");
                        StartupLog.log(ctx, "WARP: doi IP (tu panel)");
                    }
                } else {
                    o.put("ok", false).put("message", "Không biết hành động: " + action);
                }
                sendJson(out, o);
                return;
            }
            case "/api/overlay": {
                // v1.0.48: settings mutation — admin token required.
                if (!requireAdmin(headers, out)) return;
                String action = q.get("action");
                if ("enable".equals(action)) QrOverlayService.setEnabled(ctx, true);
                else if ("disable".equals(action)) QrOverlayService.setEnabled(ctx, false);
                else if ("grant".equals(action)) {
                    // Open the system overlay-permission screen for this app:
                    // without this grant the floating QR can never appear, and
                    // there is no in-app prompt for it since v1.0.5.
                    try {
                        Intent gi = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + ctx.getPackageName()));
                        gi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(gi);
                        StartupLog.log(ctx, "Mo man hinh cap quyen QR noi");
                    } catch (Exception e) {
                        StartupLog.log(ctx, "Mo man hinh cap quyen LOI: " + e);
                    }
                }
                JSONObject o = new JSONObject();
                o.put("enabled", QrOverlayService.isEnabled(ctx));
                o.put("canShow", QrOverlayService.canShow(ctx));
                sendJson(out, o);
                return;
            }
            case "/api/resolve": {
                String id = q.get("id");
                if (id == null) { sendJson(out, new JSONObject().put("error", "no id")); return; }
                sendJson(out, new JSONObject(new MesuResolver().resolve(id)));
                return;
            }
            case "/api/resolve/test": {
                // v1.0.49: resolve diagnostics — resolve ONLY (full
                // ladder), NEVER plays. Read-only: no admin token
                // needed. Rate-limited to 1 call/second (a resolve
                // costs several InnerTube calls). Answers
                // {ok, videoId, title, durationMs, attempts:[{source,
                // ok, code, detail?}], candidates, candidateList:[{kind,
                // source, itag?}]}. attempts come from the fresh
                // YoutubeApi instance (signed-in-web / signed-in-
                // tvhtml5 / signed-in-android / visionos / android /
                // invidious, in the order tried). On resolve failure
                // the attempts so far are still returned.
                long now = System.currentTimeMillis();
                if (now - lastResolveTestMs < 1000) {
                    sendJsonCode(out, 429, "Too Many Requests",
                            new JSONObject().put("ok", false).put("error", "thử lại sau 1 giây"));
                    return;
                }
                lastResolveTestMs = now;
                String raw = q.get("videoId");
                if (raw == null) raw = q.get("id");
                String id = raw == null ? null : YoutubeApi.extractId(raw);
                if (id == null || id.isEmpty()) {
                    sendJson(out, new JSONObject().put("ok", false).put("error", "thiếu videoId"));
                    return;
                }
                YoutubeApi ra = null;
                try {
                    ra = new YoutubeApi();
                    // v1.0.52: HARD 20 s cap — the resolve itself has a
                    // 25 s deadline, but a single fetch that starts
                    // just before it can still run long, and on
                    // 2026-11-29 this endpoint hung 45 s+ with no
                    // reply on a dead WARP tunnel. Run the resolve on
                    // a daemon worker and answer "resolve timeout 20s"
                    // when it does not finish in time (the worker
                    // keeps running and dies on its own deadline —
                    // it is never force-stopped). The attempts so far
                    // are still returned for diagnosis.
                    final YoutubeApi raF = ra;
                    final java.util.concurrent.atomic.AtomicReference<JSONObject> resRef =
                            new java.util.concurrent.atomic.AtomicReference<JSONObject>();
                    final java.util.concurrent.atomic.AtomicReference<Exception> errRef =
                            new java.util.concurrent.atomic.AtomicReference<Exception>();
                    Thread rt = new Thread(new Runnable() {
                        @Override public void run() {
                            try { resRef.set(raF.resolve(id, true)); }
                            catch (Exception e) { errRef.set(e); }
                        }
                    }, "resolve-test");
                    rt.setDaemon(true);
                    rt.start();
                    rt.join(20000);
                    if (rt.isAlive()) {
                        JSONObject o = new JSONObject().put("ok", false).put("videoId", id)
                                .put("error", "resolve timeout 20s");
                        o.put("attempts", ra.getResolveAttempts());
                        o.put("ipFamily", ra.getLastManifestIpFamily());
                        sendJson(out, o);
                        return;
                    }
                    if (errRef.get() != null) throw errRef.get();
                    JSONObject r = resRef.get();
                    if (r == null) throw new Exception("resolve failed");
                    JSONArray cands = r.optJSONArray("candidates");
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("videoId", id);
                    o.put("title", r.optString("title", ""));
                    o.put("durationMs", r.optLong("durationMs", 0));
                    o.put("attempts", ra.getResolveAttempts());
                    JSONArray cl = new JSONArray();
                    if (cands != null) for (int i = 0; i < cands.length(); i++) {
                        JSONObject c = cands.optJSONObject(i);
                        if (c == null) continue;
                        JSONObject one = new JSONObject();
                        one.put("kind", c.optString("kind"));
                        one.put("source", c.optString("source", ""));
                        if (c.has("itag")) one.put("itag", c.optString("itag"));
                        cl.put(one);
                    }
                    o.put("candidates", cl.length());
                    o.put("candidateList", cl);
                    // v1.0.50: family of the ip= in the first
                    // box-minted HLS manifest ("v4"/"v6"/"none").
                    o.put("ipFamily", ra.getLastManifestIpFamily());
                    sendJson(out, o);
                } catch (Exception e) {
                    String m = e.getMessage();
                    if (m != null && m.length() > 200) m = m.substring(0, 200);
                    JSONObject o = new JSONObject().put("ok", false).put("videoId", id)
                            .put("error", m == null ? "resolve failed" : m);
                    if (ra != null) o.put("attempts", ra.getResolveAttempts());
                    if (ra != null) o.put("ipFamily", ra.getLastManifestIpFamily());
                    sendJson(out, o);
                }
                return;
            }
            case "/api/update/check": {
                // v1.0.40: REMOTE UPDATE TRIGGER (POST, no body needed).
                // Starts an immediate version.json check; if a newer
                // version exists UpdateChecker downloads it and opens the
                // installer, which AutoInstallService then auto-confirms.
                // Answers {ok, message} with a short Vietnamese status.
                // Never logs or returns any token/credential.
                // v1.0.48: settings mutation — admin token required.
                if (!requireAdmin(headers, out)) return;
                JSONObject o = new JSONObject();
                UpdateChecker u = service == null ? null : service.getUpdateChecker();
                if (u == null) {
                    o.put("ok", false).put("message", "Service chưa sẵn sàng");
                } else {
                    String r = u.triggerCheck();
                    if ("checking".equals(r)) o.put("ok", true).put("message", "Đang kiểm tra bản mới…");
                    else if ("ready".equals(r)) o.put("ok", true).put("message", "Đã có bản mới — đang mở màn hình cài đặt");
                    else if ("off".equals(r)) o.put("ok", false).put("message", "Tự cập nhật đang tắt");
                    else o.put("ok", false).put("message", "Không kiểm tra được");
                    StartupLog.log(ctx, "Cap nhat: kiem tra tu xa (" + r + ")");
                }
                sendJson(out, o);
                return;
            }
            case "/api/update/status": {
                // v1.0.40: update status (GET, no body).
                // {versionCode, versionName, updateAvailable, checking}
                // plus autoUpdate / remoteVersion / state for the panel.
                JSONObject o = new JSONObject();
                UpdateChecker u = service == null ? null : service.getUpdateChecker();
                int own = UpdateChecker.ownVersionCode(ctx);
                String name = "";
                try {
                    android.content.pm.PackageInfo info = ctx.getPackageManager()
                            .getPackageInfo(ctx.getPackageName(), 0);
                    if (info != null && info.versionName != null) name = info.versionName;
                } catch (Exception ignored) { }
                o.put("versionCode", own);
                o.put("versionName", name);
                o.put("updateAvailable", u != null && u.isAvailable());
                String st = u == null ? "none" : u.getState();
                o.put("checking", "checking".equals(st) || "downloading".equals(st));
                o.put("state", st);
                o.put("autoUpdate", UpdateChecker.isAutoUpdateEnabled(ctx));
                o.put("remoteVersion", u == null ? "" : u.getRemoteVersionName());
                // v1.0.45: last update step / error (persistent) — the
                // truth about the current install attempt, readable even
                // when the log channel is dead. lastUpdateError is ""
                // when there is no failure.
                o.put("lastUpdateStep", UpdateChecker.lastStep(ctx));
                o.put("lastUpdateError", UpdateChecker.lastError(ctx));
                o.put("lastUpdateAt", UpdateChecker.lastAt(ctx));
                sendJson(out, o);
                return;
            }
            case "/api/update": {
                // v1.0.27: self-update control — toggle only. The check /
                // download / install prompt all run inside UpdateChecker
                // (service start + 1 min watchdog poll, v1.0.40; the panel just
                // flips the auto_update flag (default ON) and reads status.
                // v1.0.40: action "accessibility" opens the TV's
                // Accessibility settings so the user can enable the
                // AutoInstallService once (it is OFF by default).
                // v1.0.48: settings mutation — admin token required.
                if (!requireAdmin(headers, out)) return;
                String action = q.get("action");
                if ("toggle".equals(action)) {
                    boolean on = !UpdateChecker.isAutoUpdateEnabled(ctx);
                    UpdateChecker.setAutoUpdateEnabled(ctx, on);
                    StartupLog.log(ctx, "Tu cap nhat: " + (on ? "BAT" : "TAT"));
                } else if ("accessibility".equals(action)) {
                    try {
                        Intent ai = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                        ai.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(ai);
                        StartupLog.log(ctx, "Mo man hinh Tro nang (bat AutoInstall)");
                    } catch (Exception e) {
                        StartupLog.log(ctx, "Mo man hinh Tro nang LOI: " + e);
                    }
                }
                JSONObject o = new JSONObject();
                UpdateChecker u = service == null ? null : service.getUpdateChecker();
                o.put("autoUpdate", UpdateChecker.isAutoUpdateEnabled(ctx));
                o.put("updateAvailable", u != null && u.isAvailable());
                o.put("updateVersion", u == null ? "" : u.getRemoteVersionName());
                o.put("updateState", u == null ? "none" : u.getState());
                sendJson(out, o);
                return;
            }
            case "/api/fix": {
                // v1.0.37: manual video-fix buttons (Settings tab,
                // "Sửa lỗi video"). Every action logs "Sua loi: ..." and
                // answers {ok, message} for the panel toast. A failed
                // action never touches the player (force360 with no
                // itag 18) or leaves it in a recoverable state
                // (restartplayer: every later play() rebuilds the
                // player via ensurePlayer()). restartapp answers FIRST
                // — PlayerService.restartApp() only schedules the kill
                // ~800 ms later so this reply flushes before the
                // process dies. NOTE: after restartapp the Pinggy
                // tunnel mints a NEW public URL, so the message tells
                // the user to re-scan the TV QR.
                // v1.0.48: settings mutation — admin token required.
                if (!requireAdmin(headers, out)) return;
                String action = q.get("action");
                if (action == null) action = q.get("a");
                JSONObject o = new JSONObject();
                try {
                    if ("refresh".equals(action)) {
                        // Fresh session + fresh resolve + replay the
                        // current track (the auto 403 path does the
                        // same; this is the manual version of it).
                        try { new YoutubeApi().clearSession(); } catch (Exception ignored) { }
                        try { api.clearSession(); } catch (Exception ignored) { }
                        LibraryState.Item cur = library.current();
                        if (cur == null) {
                            o.put("ok", false).put("message", "Không có bài đang phát");
                        } else {
                            if (service != null) service.userPlayNow(cur); // v1.0.38: manual fix cancels the backoff wait
                            else player.play(cur.id, cur.title == null ? "" : cur.title);
                            o.put("ok", true).put("message", "Đã lấy link mới, đang phát lại");
                        }
                        StartupLog.log(ctx, "Sua loi: refresh " + (library.current() == null ? "khong co bai" : library.current().id));
                    } else if ("force360".equals(action)) {
                        LibraryState.Item cur = library.current();
                        if (cur == null) {
                            o.put("ok", false).put("message", "Không có bài đang phát");
                        } else {
                            // v1.0.38: full ladder — the quiet resolve
                            // returns a single VISIONOS HLS candidate and
                            // has no itag 18 to force; this button needs
                            // the full candidate list.
                            JSONObject r = new YoutubeApi().resolve(cur.id, true);
                            JSONArray cands = r.optJSONArray("candidates");
                            JSONObject itag18 = null;
                            if (cands != null) {
                                for (int i = 0; i < cands.length(); i++) {
                                    JSONObject c = cands.optJSONObject(i);
                                    if (c != null && "progressive".equals(c.optString("kind"))
                                            && "18".equals(c.optString("itag"))) { itag18 = c; break; }
                                }
                            }
                            if (itag18 == null) {
                                o.put("ok", false).put("message", "Không có bản 360p");
                            } else {
                                JSONArray one = new JSONArray();
                                one.put(itag18);
                                if (service != null) service.playCandidates(cur, one);
                                else player.playCandidates(cur.id, cur.title == null ? "" : cur.title, one);
                                o.put("ok", true).put("message", "Đang phát bản 360p");
                            }
                        }
                        StartupLog.log(ctx, "Sua loi: force360 " + (library.current() == null ? "khong co bai" : library.current().id));
                    } else if ("nextsource".equals(action)) {
                        if (service == null) {
                            o.put("ok", false).put("message", "Service chưa sẵn sàng");
                        } else if (service.nextCandidate()) {
                            o.put("ok", true).put("message", "Đã đổi nguồn phát");
                        } else {
                            o.put("ok", false).put("message", "Hết nguồn khác để thử");
                        }
                        StartupLog.log(ctx, "Sua loi: nextsource");
                    } else if ("restartplayer".equals(action)) {
                        if (service == null) {
                            o.put("ok", false).put("message", "Service chưa sẵn sàng");
                        } else if (service.restartPlayer()) {
                            o.put("ok", true).put("message", "Đã khởi động lại trình phát, đang phát lại");
                        } else {
                            o.put("ok", false).put("message", "Không có bài đang phát");
                        }
                        StartupLog.log(ctx, "Sua loi: restartplayer");
                    } else if ("restartapp".equals(action)) {
                        if (service == null) {
                            o.put("ok", false).put("message", "Service chưa sẵn sàng");
                        } else {
                            o.put("ok", true).put("message", "Đang khởi động lại ứng dụng — quét lại QR trên TV để mở bảng điều khiển mới");
                            StartupLog.log(ctx, "Sua loi: restartapp");
                            sendJson(out, o);
                            service.restartApp();
                            return;
                        }
                    } else {
                        o.put("ok", false).put("message", "Không biết hành động: " + action);
                    }
                } catch (Exception e) {
                    StartupLog.log(ctx, "Sua loi: " + action + " LOI: " + e);
                    try { o.put("ok", false).put("message", "Lỗi: " + e.getMessage()); } catch (Exception ignored) { }
                }
                sendJson(out, o);
                return;
            }
            case "/stream": {
                proxyStream(q.get("u"), headers, out);
                return;
            }
            default:
                send(out, 404, "text/plain", "not found".getBytes("UTF-8"));
        }
    }

    /** Proxy a remote media URL (manifests / .m3u8 / googlevideo) with Range passthrough.
     * v1.0.50: over the shared OkHttp client (Ipv4FirstDns) — the
     * proxied URL was minted over IPv4-first DNS, so the proxy's own
     * fetch must use the same stack, or the segment 403s exactly
     * like a direct fetch would. Same wire behaviour as before:
     * same status line, Content-Type / Content-Length /
     * Content-Range passthrough, Range forwarded, body streamed
     * (error bodies included). */
    private void proxyStream(String urlStr, Map<String, String> headers, OutputStream out) throws Exception {
        if (urlStr == null || urlStr.isEmpty()) {
            send(out, 400, "text/plain", "missing u".getBytes("UTF-8"));
            return;
        }
        okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(urlStr)
                .header("User-Agent", YoutubeApi.UA);
        String range = headers.get("range");
        if (range != null) rb.header("Range", range);
        okhttp3.Response resp = HttpClients.youtube().newCall(rb.build()).execute();
        try {
            int code = resp.code();
            String ct = resp.header("Content-Type");
            if (ct == null) ct = "application/octet-stream";
            okhttp3.ResponseBody rb2 = resp.body();
            long len = rb2 == null ? -1 : rb2.contentLength();
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(code).append(" OK\r\n");
            head.append("Content-Type: ").append(ct).append("\r\n");
            if (len >= 0) head.append("Content-Length: ").append(len).append("\r\n");
            String cr = resp.header("Content-Range");
            if (cr != null) head.append("Content-Range: ").append(cr).append("\r\n");
            head.append("Accept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n");
            out.write(head.toString().getBytes("UTF-8"));
            if (rb2 != null) {
                InputStream in = rb2.byteStream();
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                in.close();
            }
            out.flush();
        } finally {
            resp.close();
        }
    }

    // ================= embedded pages =================

    private static final String COMMON_CSS =
        "body{background:#09090d;color:#f5f5f5;font-family:sans-serif;margin:0;padding:16px;font-size:22px}" +
        "h1{font-size:30px;margin:8px 0}h2{font-size:26px;margin:18px 0 8px}" +
        "button,input{font-size:24px;padding:12px 18px;margin:6px;border-radius:10px;border:1px solid #555;background:#1c1c22;color:#fff}" +
        "button:focus,input:focus{outline:3px solid #d9a441}button{background:#2a2a33}" +
        ".row{display:flex;gap:10px;flex-wrap:wrap;align-items:center}" +
        ".item{padding:12px;border-bottom:1px solid #333;cursor:pointer}.item:hover{background:#1c1c22}" +
        ".item img{width:160px;vertical-align:middle;margin-right:12px}" +
        ".muted{color:#aaa;font-size:20px}.url{word-break:break-all;color:#7dd3fc}" +
        "#q{flex:1;min-width:280px}";

    /** Phone control panel (served at / and /panel).
     * v1.0.32: APPROVED flat redesign (user-approved demo
     * panel-demo-flat.html, built from the real layout, not the
     * Gathin card layout): bg #0b0b10, hairline dividers #26262e,
     * accent #ff3b57, muted #a8a8b8 — NO cards anywhere. Slim header
     * ("Karaoke" + live status dot/text), now-playing bar with a
     * 72px thumb and a one-line ELLIPSIS title (no marquee — the
     * user complained titles get clipped mid-scroll), 2px progress
     * line + times, ONE row with prev/play/next + volume slider +
     * %, slim 40px search (Enter to search, mic = SpeechRecognition
     * vi-VN), flat rows (44px thumbs, ellipsis titles) separated
     * only by hairlines, and a fixed 44px bottom tab bar (Tìm bài /
     * Hàng chờ + count badge / Playlist / Cài đặt). The "Cài đặt"
     * tab holds the old "Hệ thống" footer (self-update row + toggle,
     * QR Hiện/Ẩn, Pinggy restart, LAN + public link rows).
     * v1.0.53: search returns mixed video + channel results with a
     * type filter (Tất cả / Video / Kênh) and InnerTube continuation
     * paging (/api/search?continuation=, /api/channel/videos) —
     * the v1.0.32 channel-view cut is undone; swipe right on a
     * SEARCH row adds to the queue (tab Tìm kiếm only — the queue
     * tab's right-swipe = delete is untouched, separate handler).
     * KEPT from the v1.0.29 Gathin port: the window.fetch shim
     * (Pinggy Caution handshake + one retry), refresh() every
     * 2500 ms, updFoot() every 15 s, InnerTube continuation paging
     * for search + channel videos (no cap, infinite scroll), queue drag-reorder + swipe-right
     * delete + swipe-left add-to-playlist (queue tab only, untouched),
     * v1.0.56: user hated v1.0.55 cards on his phone (18:02, search
     * 'Mr beast'): result cards still 'to đùng', the 2 round buttons
     * on the right eat title space and cut titles mid-word. Flat
     * icon buttons ONLY on result rows (red ▶ + grey queue icon,
     * ~22px glyphs, 36x44 tap area, NO circle bg/border), button
     * cluster flush to the right edge (4px), 6px between icons;
     * cards tighter (6px vertical padding, ~92px tall), list side
     * margins 8px. Queue rows / playlist tracks keep their round
     * buttons; now-playing controls stay round (48px/pause 56px).
     * search rows swipe-right add-to-queue, playlist bottom sheet,
     * paste row, all /api/* call sites via post().
     * v1.0.63: enqueue feedback — nut +Queue thanh dau ✓ xanh ~1s,
     * hang pulse xanh 1 nhip, toast "Đã thêm vào hàng chờ ✓" canh
     * giua bang margin auto (khong dung left:50%+translate), tu tat
     * sau 2.6s; loi thi toast do. Loading spinner thong nhat (.spin):
     * tim kiem, tai them (bMore/chMore), mo kenh, playlist, lan dau
     * mo panel (spinner o header status). Sua loi CSS: thua 1 dau '}'
     * ngay truoc #toast khien toan bo rule #toast bi bo qua tren
     * iPhone (toast hien dang text tron, lech trai, khong co nen).
     * v1.0.64: VFX three.js (UMD 0.160.0, nhung san vao panel — khong
     * CDN, chay duoc ca khi chi co LAN): 1 canvas #vfx sau noi dung +
     * 1 renderer (DPR cap 1.5, dung khi tab an); hat 3D phase rieng +
     * parallax nhe khi keo; equalizer sau the .now (nhay theo thoi gian
     * thuc khi dang phat, dung yen khi tam dung); confetti no tu nut
     * +Queue (duong enqAdd); aurora sau header; chuyen tab stagger
     * 30-80ms (row-in, chi transform+opacity, ease-out .23,1,.32,1);
     * cong tac "Hieu ung 3D" trong Cai dat (mac dinh Bat, luu
     * localStorage), fallback nen phang neu khong co WebGL, ton
     * trong prefers-reduced-motion. Tat chi dung rAF + an canvas
     * (renderer giu nguyen — tao lai renderer tren cung canvas sau
     * khi dispose gay loi texImage3D tren WebGL SwiftShader). */
private static final String PAGE =
        "<!DOCTYPE html><html lang=\"vi\"><head><meta charset=\"utf-8\"><meta name=\"viewport\"" +
        " content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no\"><title>Karaoke · Điều khiển từ" +
        " xa</title><style>*{box-sizing:border-box;-webkit-user-select:none;user-select:none;-webkit-touch-callout:none;-webkit-tap-highlight-color:transparent}input,textarea{-webkit-user-s" +
        "elect:text;user-select:text}button{touch-action:manipulation}body{margin:0;touch-action:manipulation;font-family:system-ui,sans-serif;background:#0b0b10;color:#f2f2f7;padding-botto" +
        "m:calc(44px + 16px + env(safe-area-inset-bottom))}#vfx{position:fixed;inset:0;width:100%;height:100%;z-index:0;pointer-events:none;display:block}.wrap{max-width:640px;margin:0 auto;position:relative;z-index:1}h2{font-size:14px;color:#b9b9c7;margin:16px 16px" +
        " 6px;text-transform:uppercase;letter-spacing:.06em}header{display:flex;align-items:center;justify-content:space-between;padding:10px 16px 6px;border-bottom:1px solid" +
        " #26262e}header .title{display:flex;align-items:center;gap:8px;font-size:20px;font-weight:700}header .title svg{width:22px;height:22px}header" +
        " .status{color:#22c55e;font-size:13px;font-weight:600;display:flex;align-items:center;gap:5px}header .status.paused{color:#a8a8b8}header" +
        " .dot{width:7px;height:7px;border-radius:50%;background:#22c55e}header .status.paused .dot{background:#8a8a98}.now{display:flex;align-items:center;gap:12px;padding:11px 16px" +
        " 2px}.now img{width:84px;height:84px;object-fit:cover;border-radius:10px;background:#26262f;flex:none}.now .meta{flex:1;min-width:0;align-self:stretch;display:flex;flex-direction:column;justify-content:space-between}.now" +
        " .t{font-size:15px;font-weight:700;white-space:nowrap;overflow:hidden}.now" +
        " .a{font-size:13px;color:#a8a8b8;margin-top:3px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.prog{padding:6px 16px;cursor:pointer;touch-action:none}.prog" +
        " .bar{height:2px;background:#2c2c34;border-radius:2px;overflow:hidden}.prog .bar i{display:block;height:100%;width:0%;background:#ff3b57;transition:width .25s linear}.prog" +
        " .time{display:flex;justify-content:space-between;color:#a8a8b8;font-size:11px;margin-top:5px}.ctl{display:flex;align-items:center;gap:8px;padding:8px 16px 6px;border-bottom:1px" +
        " solid #26262e}.ctl button{width:48px;height:48px;border-radius:50%;border:1px solid" +
        " #3a3a44;background:#17171f;color:#fff;display:inline-flex;align-items:center;justify-content:center;flex:none;cursor:pointer}.ctl" +
        " button.main{width:56px;height:56px;background:#ff3b57;border-color:#ff3b57}.ctl button" +
        " svg{width:22px;height:22px;display:block}.vol{display:flex;align-items:center;gap:8px;flex:1;min-width:0;margin-left:6px}.vol" +
        " svg{width:18px;height:18px;display:block;flex:none}.vol input{flex:1;min-width:0;accent-color:#ff3b57;height:28px}.vol" +
        " .vv{font-size:13px;min-width:38px;text-align:right}.search{display:flex;gap:8px;margin:6px 16px 0}.search input{flex:1;min-width:0;padding:0" +
        " 14px;height:40px;border-radius:20px;border:1px solid #2c2c34;background:#17171f;color:#fff;font-size:14px}.search input::placeholder{color:#8a8a98}.search" +
        " button.mic{width:32px;height:32px;border-radius:50%;border:0;background:#ff3b57;color:#fff;display:inline-flex;align-items:center;justify-content:center;flex:none;cursor:pointer}." +
        "search button.mic svg{width:16px;height:16px;display:block}.paste{display:flex;gap:8px;margin:8px 16px 0}.paste button{flex:1;padding:11px 14px;border-radius:12px;border:1px solid" +
        " #34343f;background:#1e1e28;color:#fff;font-size:14px;white-space:nowrap;cursor:pointer}.paste" +
        " button.go{background:#ff3b57;border-color:#ff3b57;font-weight:700}.note{color:#9a9aad;font-size:13px;margin:4px 16px" +
        " 0;min-height:0}.list{margin-top:8px}.chips{display:flex;gap:8px;margin:10px 16px 0}.chips .rcount{margin-left:auto;font-size:13px;color:#a8a8b8;align-self:center;white-space:nowrap}.chips button{border:1px solid" +
        " #34343f;background:#1e1e28;color:#fff;border-radius:999px;padding:7px 14px;font-size:13px;cursor:pointer;font-family:inherit}.chips" +
        " button.on{background:#ff3b57;border-color:#ff3b57;font-weight:700}.chrow img{width:64px;height:64px;border-radius:50%!important}.plbar" +
        " img{width:32px;height:32px;border-radius:50%;object-fit:cover;flex:none;background:#26262f}.spin{width:18px;height:18px;border:2px solid" +
        " #34343f;border-top-color:#ff3b57;border-radius:50%;margin:12px auto;animation:spn .7s linear infinite}@keyframes" +
        " spn{to{transform:rotate(360deg)}}.spin.sm{width:14px;height:14px;margin:0;flex:none}.loadrow{display:flex;align-items:center;gap:8px;color:#8a8a99;font-size:13.5px;padding:6px 8px}@keyframes enqPulse{0%{background-color:#0b0b10}35%{background-color:#173a24}100%{background-color:#0b0b10}}.row.enq-pulse{animation:enqPulse .9s ease}.qbar{display:flex;align-items:center;justify-content:space-between;padding:12px 16px 0}.qbar .qt{font-size:14px;font-weight:700}.qbar" +
        " button{border:1px solid #ff3b57;background:transparent;color:#ff8fa3;border-radius:10px;padding:7px" +
        " 12px;font-size:13px;cursor:pointer}.row{display:flex;gap:12px;align-items:center;padding:4px 4px 4px 8px;border-bottom:1px solid #26262e}.row" +
        " img{width:108px;height:61px;object-fit:cover;border-radius:6px;background:#26262f;flex:none}.row .inf{flex:1;min-width:0}.row" +
        " .t{font-size:12px;font-weight:700;white-space:nowrap;overflow:hidden}.row" +
        " .a{font-size:12px;color:#a8a8b8;margin-top:2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.row button{border:1px solid" +
        " #34343f;background:#1e1e28;color:#fff;border-radius:50%;width:44px;height:44px;padding:0;font-size:14px;white-space:nowrap;display:inline-flex;align-items:center;justify-content:c" +
        "enter;flex:none;cursor:pointer}.row button.txt{width:auto;min-width:44px;height:44px;border-radius:22px;padding:0 14px}.row button.go{background:#ff3b57;border-color:#ff3b57;font-weight:700}.row button svg{width:19px;height:19px;display:block}.row .acts{display:inline-flex;gap:6px;align-items:center;flex:none;align-self:flex-end}.row .sub{display:flex;align-items:center;gap:6px}.row .sub .a{margin-top:0;flex:1;min-width:0}.row .sub .acts{align-self:center}.row button.flat{border:0;background:transparent;box-shadow:none;width:36px;height:44px;padding:0;border-radius:8px}.row button.flat.go{background:transparent;border-color:transparent;color:#ff3b57}.row button.flat.enq{color:#a8a8b8}.row button.flat.enq-ok{color:#22c55e;font-size:20px;font-weight:700}.row button.flat svg{width:22px;height:22px;display:block}.row.now{outline:2px" +
        " solid #ff3b57;outline-offset:-2px;border-radius:10px}.row{touch-action:pan-y}.drag{cursor:grab;touch-action:none;color:#666672;font-size:15px;line-height:1;padding:0 0 0" +
        " 1px;user-select:none;-webkit-user-select:none}.drag svg{width:15px;height:15px;display:block}.row.dragging{opacity:.94;box-shadow:0 10px 24px" +
        " rgba(0,0,0,.55);z-index:3;position:relative}.swrap{position:relative;overflow:hidden;border-bottom:1px solid #26262e}.swrap" +
        " .row{border-bottom:none;background:#0b0b10;position:relative;z-index:1}.swlab{position:absolute;top:0;bottom:0;left:0;right:0;display:flex;align-items:center;gap:7px;font-size:13." +
        "5px;font-weight:700;opacity:0;pointer-events:none;padding:0 8px}.swlab" +
        " svg{width:18px;height:18px;flex:none}.swl{justify-content:flex-start;color:#ff8fa3;background:rgba(255,59,87,.16)}.swr{justify-content:flex-end;color:#b3adff;background:rgba(120,1" +
        "10,255,.16)}.swrap.now{outline:2px solid #ff3b57;outline-offset:-2px;border-radius:10px}.swrap.dragging{opacity:.94;box-shadow:0 10px 24px" +
        " rgba(0,0,0,.55);z-index:3}.empty{color:#8a8a99;font-size:13.5px;padding:6px 8px}.more{display:flex;align-items:center;justify-content:center;gap:8px;width:calc(100% - 16px);margin:10px 8px" +
        " 0;padding:12px;border-radius:12px;border:1px solid" +
        " #34343f;background:#1e1e28;color:#fff;font-size:14px;cursor:pointer}.sysrow{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-top:2px;padding:6px 16px}.sysrow" +
        " .lbl{font-size:13.5px;color:#b9b9c7;margin-right:2px}.sysrow button{border:1px solid #34343f;background:#1e1e28;color:#fff;border-radius:10px;padding:8px" +
        " 12px;font-size:13px;cursor:pointer}.sysrow .url{word-break:break-all;color:#7dd3fc;font-size:13px}.sysrow input[type=password],.sysrow" +
        " input[type=file]{flex:1;min-width:140px;background:#1e1e28;border:1px solid #34343f;color:#fff;border-radius:10px;padding:8px 12px;font-size:13px;font-family:inherit}.sysrow" +
        " select{flex:1;min-width:140px;background:#1e1e28;border:1px solid #34343f;color:#fff;border-radius:10px;padding:8px" +
        " 12px;font-size:13px;font-family:inherit}.sheet{position:fixed;left:0;right:0;bottom:0;background:#1d1d27;border-top:1px solid #33333f;border-radius:16px 16px 0 0;padding:14px" +
        " 16px calc(14px + env(safe-area-inset-bottom));z-index:60;display:none;max-height:60vh;overflow:auto}.sheet.open{display:block;animation:sheetUp .22s ease}.sheet h3{margin:2px 0" +
        " 10px;font-size:16px}.plrow{display:block;width:100%;text-align:left;background:#26262f;color:#fff;border:1px solid #383844;border-radius:10px;padding:11px" +
        " 12px;font-size:15px;margin:0 0 8px;cursor:pointer;font-family:inherit}.plbar{display:flex;align-items:center;gap:10px;margin-top:10px;padding:0 16px}.plbar button{border:1px" +
        " solid #34343f;background:#1e1e28;color:#fff;border-radius:10px;padding:8px 12px;font-size:13.5px;flex:none;cursor:pointer}.plbar" +
        " span{font-weight:700;font-size:15px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}#plists{padding:0 16px}#plTracks{padding:0 8px}" +
        "#toast{position:fixed;left:0;right:0;margin-left:auto;margin-right:auto;width:-webkit-max-content;width:max-content;max-width:calc(100vw - 32px);bottom:calc(44px + 22px + env(safe-area-inset-bottom));background:#26262f;border:1px solid" +
        " #3a3a48;color:#fff;padding:9px 16px;border-radius:999px;font-size:14px;line-height:1.35;text-align:center;z-index:70;display:block;opacity:0;visibility:hidden;white-space:normal;overflow-wrap:break-word;transform:translateY(8px);transition:opacity .18s ease,transform .18s ease,visibility" +
        " .18s;pointer-events:none}#toast.show{opacity:1;visibility:visible;transform:translateY(0)}#toast.err{background:#3a1d22;border-color:#ff3b57;color:#ffd7dd}nav{position:fixed;left:0;right:0;bottom:0;height:44px;background:#0b0b10;border-top:" +
        "1px solid #26262e;z-index:40}nav .in{max-width:640px;margin:0 auto;display:flex;height:100%}nav" +
        " button{flex:1;background:none;border:0;color:#8a8a98;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:1px;position:relative;font-family:inherit;cur" +
        "sor:pointer;padding:0}nav button.on{color:#ff3b57}nav button svg{width:18px;height:18px;display:block}nav button .lb{font-size:10px;line-height:1;font-weight:600}nav button" +
        " .bdg{position:absolute;top:3px;right:calc(50% -" +
        " 22px);background:#ff3b57;color:#fff;font-size:9px;font-weight:700;min-width:15px;height:15px;border-radius:8px;display:flex;align-items:center;justify-content:center;padding:0" +
        " 4px}/* v1.0.54: animation + phan hoi bam — nhe, nhanh, khong pha vuot. Nut bam thu nho + sang len ngay khi cham; hang chi doi nen (KHONG doi transform — transform cua hang do JS" +
        " vuot quan ly); ripple theo diem cham; chuyen tab / mo sheet / toast truot muot. Giam chuyen dong neu may dat che do do. */button{transition:transform .12s ease,background-color" +
        " .15s ease,filter .15s ease}button:active{transform:scale(.96);filter:brightness(1.3)}.row button:active{transform:scale(.92)}.chips" +
        " button:active{transform:scale(.94)}.row:active{background-color:#181820}nav button{transition:transform .12s ease,color .15s ease}nav button:active{transform:scale(.9)}nav" +
        " button.on{animation:navPop .18s ease}@keyframes" +
        " navPop{0%{transform:scale(.85)}100%{transform:scale(1)}}button,.row,.plrow{position:relative;overflow:hidden}.rip{position:absolute;border-radius:50%;background:rgba(255,255,255,." +
        "22);transform:scale(0);animation:ripA .45s ease-out forwards;pointer-events:none;z-index:5}@keyframes ripA{to{transform:scale(1);opacity:0}}.tabIn{animation:tabIn .18s" +
        " ease}@keyframes tabIn{from{opacity:0;transform:translateY(6px)}to{opacity:1;transform:none}}.row-in{animation:rowIn .24s cubic-bezier(.23,1,.32,1) backwards}@keyframes rowIn{from{opacity:0;transform:translateY(8px)}to{opacity:1;transform:none}}.skel{height:69px;margin:0 8px" +
        " 8px;border-radius:10px;background:linear-gradient(90deg,#17171f 25%,#23232e 50%,#17171f 75%);background-size:200% 100%;animation:shim 1.1s linear infinite}@keyframes" +
        " shim{to{background-position:-200% 0}}/* v1.0.55: marquee tieu de 1 dong — chi chay khi chu tran (JS gan .mq-on), chay tren span ben trong (khong dung transform cua hang — transform do JS vuot quan ly); tam dung khi dang vuot (mq-pause) hoac keo (dragging). */.mq{display:inline-block;white-space:nowrap;will-change:transform}.mq-on .mq{animation:mqA var(--mq-dur,12s) linear infinite}@keyframes mqA{0%{transform:translateX(0)}15%{transform:translateX(0)}85%{transform:translateX(-50%)}100%{transform:translateX(-50%)}}.mq-pause .mq,.dragging .mq{animation-play-state:paused}@media (prefers-reduced-motion:reduce){*{animation-duration:.01ms!important;transition-duration:.01ms!important}.mq-on .mq{animation:none!important}}</style></head><body><canvas id=\"vfx\"></canvas><div" +
        " class=\"wrap\"><header><div class=\"title\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\"" +
        " stroke-linejoin=\"round\"><path d=\"M4 16v-3.2a8 8 0 0 1 16 0V16\"/><rect x=\"3\" y=\"14.5\" width=\"4.4\" height=\"6.4\" rx=\"2.2\"/><rect x=\"16.6\" y=\"14.5\" width=\"4.4\"" +
        " height=\"6.4\" rx=\"2.2\"/></svg> Karaoke</div><div class=\"status paused\" id=\"hdrStatus\"><span class=\"dot\"></span><span class=\"spin sm\" id=\"hdrSpin\"></span><span id=\"hdrStatusTxt\">Đang" +
        " tải…</span></div></header><div class=\"now\"><img id=\"npImg\" alt=\"\"><div class=\"meta\"><div class=\"t\" id=\"npTitle\"><span class=\"mq\">Chưa phát bài nào</span></div><div class=\"a\"" +
        " id=\"npArtist\">Tìm bài bên dưới rồi bấm Phát nhé</div><div class=\"a\" id=\"npQuality\"></div></div></div><div class=\"prog\"><div class=\"bar\"><i" +
        " id=\"progFill\"></i></div><div class=\"time\"><span id=\"progPos\">0:00</span><span id=\"progDur\">0:00</span></div></div><div class=\"ctl\"><button id=\"bPrev\"><svg viewBox=\"0" +
        " 0 24 24\" fill=\"currentColor\"><path d=\"M18 6L9.5 12 18 18z\"/><rect x=\"5.7\" y=\"6\" width=\"2.8\" height=\"12\" rx=\"1\"/></svg></button><button id=\"bPlay\"" +
        " class=\"main\"><svg viewBox=\"0 0 22 22\" fill=\"currentColor\"><path d=\"M1 1v20l20-10z\"/></svg></button><button id=\"bNext\"><svg viewBox=\"0 0 24 24\"" +
        " fill=\"currentColor\"><path d=\"M6 6l8.5 6L6 18z\"/><rect x=\"15.5\" y=\"6\" width=\"2.8\" height=\"12\" rx=\"1\"/></svg></button><div class=\"vol\"><svg viewBox=\"0 0 24 24\"" +
        " fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 9.5v5h3.5L13 19V5L7.5 9.5H4z\" fill=\"currentColor\"" +
        " stroke=\"none\"/><path d=\"M15.5 9.2a4 4 0 0 1 0 5.6M18 6.8a7.4 7.4 0 0 1 0 10.4\"/></svg><input type=\"range\" id=\"vol\" min=\"0\" max=\"100\" step=\"1\" value=\"100\"><span" +
        " class=\"vv\" id=\"volVal\"></span></div></div><div id=\"tabSearch\"><div class=\"search\"><input id=\"q\" placeholder=\"Tìm bài hát, kênh...\" enterkeyhint=\"search\"><button" +
        " id=\"bMic\" class=\"mic\" title=\"Tìm bằng giọng nói\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\"" +
        " stroke-linejoin=\"round\"><rect x=\"9\" y=\"2.8\" width=\"6\" height=\"11\" rx=\"3\"/><path d=\"M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3.2\"/></svg></button></div><div" +
        " class=\"chips\" id=\"typeChips\"><button data-t=\"all\" class=\"on\">Tất cả</button><button data-t=\"video\">Video</button><button data-t=\"channel\">Kênh</button><span class=\"rcount\" id=\"resCount\"></span></div><div" +
        " class=\"paste\" id=\"linkRow\" style=\"display:none\"><button id=\"bPastePlay\" class=\"go\">Phát ngay</button><button id=\"bPasteQueue\">+ Cho vào hàng chờ</button></div><div" +
        " class=\"note\" id=\"pasteNote\"></div><div class=\"list\" id=\"results\"></div><button class=\"more\" id=\"bMore\" style=\"display:none\">Xem thêm kết quả</button><div" +
        " class=\"spin\" id=\"searchSpin\" style=\"display:none\"></div><div id=\"moreSentinel\"></div><div id=\"chView\" style=\"display:none\"><div class=\"plbar\"><button" +
        " id=\"chBack\">← Kết quả tìm kiếm</button><img id=\"chAvatar\" alt=\"\"><span id=\"chName\"></span></div><div class=\"note\" id=\"chSubs\"></div><div class=\"list\"" +
        " id=\"chResults\"></div><button class=\"more\" id=\"chMore\" style=\"display:none\">Xem thêm video</button><div class=\"spin\" id=\"chSpin\" style=\"display:none\"></div><div" +
        " id=\"chSentinel\"></div></div></div><div id=\"tabQueue\" style=\"display:none\"><div class=\"qbar\"><span class=\"qt\">Hàng chờ</span><button id=\"bClearQueue\">Dọn" +
        " sạch</button></div><div class=\"list\" id=\"queue\"></div></div><div id=\"tabPl\" style=\"display:none\"><div id=\"plHome\"><div id=\"plists\"></div><button class=\"more\"" +
        " id=\"bPlNew\">+ Tạo playlist mới</button></div><div id=\"plDetail\" style=\"display:none\"><div class=\"plbar\"><button id=\"plBack\">&#8592; Danh sách</button><span" +
        " id=\"plName\"></span></div><div class=\"paste\"><button id=\"bPlPlayAll\" class=\"go\">Phát tất cả</button><button id=\"bPlEnqAll\">+ Hàng chờ</button><button id=\"bPlDel\">Xoá" +
        " playlist</button></div><div id=\"plTracks\" style=\"margin-top:6px\"></div></div></div><div id=\"tabSettings\" style=\"display:none\"><div id=\"settingsLocked\"><h2>Cài đặt —" +
        " đăng nhập</h2><div class=\"sysrow\"><span class=\"lbl\">Mật khẩu</span><input type=\"password\" id=\"adminPass\" placeholder=\"Mật khẩu quản trị\" autocomplete=\"off\"" +
        " autocapitalize=\"off\" spellcheck=\"false\"><button id=\"adminLoginBtn\">Mở cài đặt</button></div></div><div id=\"settingsBody\" style=\"display:none\"><h2>Cài đặt</h2><div" +
        " class=\"sysrow\"><span class=\"lbl\">Cập nhật <span id=\"upd\"></span></span><button id=\"updTgl\">Bật/Tắt tự cập nhật</button><button id=\"updCheck\">Kiểm tra" +
        " ngay</button><button id=\"updAcc\">Bật tự cài đặt</button></div><h2>Chất lượng video</h2><div class=\"sysrow\"><span class=\"lbl\">Chất lượng</span><select" +
        " id=\"qualitySel\"><option value=\"auto\">Tự động</option><option value=\"144p\">144p</option><option value=\"240p\">240p</option><option value=\"360p\">360p</option><option" +
        " value=\"480p\">480p</option><option value=\"720p\">720p</option><option value=\"1080p\">1080p</option><option value=\"1080p60\">1080p60</option><option value=\"1440p\">1440p (2K)</option><option value=\"1440p60\">1440p60 (2K)</option></select></div><h2>Mã QR nổi</h2><div class=\"sysrow\"><span class=\"lbl\">Vị trí QR</span><select id=\"qrPosSel\"><option value=\"tl\">Trên-trái</option><option value=\"tr\" selected>Trên-phải</option><option value=\"bl\">Dưới-trái</option><option value=\"br\">Dưới-phải</option></select></div><div class=\"sysrow\"><span class=\"lbl\">Cỡ QR</span><input type=\"range\" id=\"qrSizeRange\" min=\"32\" max=\"128\" step=\"4\" value=\"64\"><span class=\"url\" id=\"qrSizeVal\">64dp</span></div><div class=\"sysrow\"><span class=\"lbl\">Viền trắng QR</span><input type=\"range\" id=\"qrPadRange\" min=\"0\" max=\"16\" step=\"1\" value=\"4\"><span class=\"url\" id=\"qrPadVal\">4dp</span></div><h2>Hiệu ứng 3D</h2><div class=\"sysrow\"><span class=\"lbl\">Hiệu ứng 3D</span><button id=\"vfxTgl\">Tắt hiệu ứng 3D</button><span class=\"url\" id=\"vfxState\">Đang bật</span></div><h2>Cập nhật bằng" +
        " file APK</h2><div class=\"sysrow\"><span class=\"lbl\">File APK</span><input type=\"file\" id=\"updFile\" accept=\".apk,application/vnd.android.package-archive\"><button" +
        " id=\"updUpload\">Tải lên</button></div><div class=\"sysrow\"><span class=\"lbl\"></span><span class=\"url\" id=\"updUploadStatus\"></span></div><div class=\"sysrow\"><span" +
        " class=\"lbl\">QR nổi · Pinggy</span><button id=\"ovOn\">Hiện QR</button><button id=\"ovOff\">Ẩn QR</button><button id=\"pgRe\">Đổi link</button></div><div class=\"sysrow\"><span" +
        " class=\"lbl\">Bảng điều khiển</span><span class=\"url\" id=\"lanUrl\"></span></div><div class=\"sysrow\"><span class=\"lbl\">Link công khai</span><span class=\"url\"" +
        " id=\"pgUrl\"></span></div><h2>Tài khoản YouTube</h2><div class=\"sysrow\"><span class=\"lbl\">Trạng thái</span><span class=\"url\" id=\"authStatus\"></span></div><div" +
        " class=\"sysrow\"><span class=\"lbl\">Client OAuth</span><input type=\"password\" id=\"authClientId\" placeholder=\"Client ID\" autocomplete=\"off\" autocapitalize=\"off\"" +
        " spellcheck=\"false\"><input type=\"password\" id=\"authClientSecret\" placeholder=\"Client secret\" autocomplete=\"off\" autocapitalize=\"off\" spellcheck=\"false\"><button" +
        " id=\"authSecretSave\">Lưu</button></div><div class=\"sysrow\"><span class=\"lbl\"></span><button id=\"authLogin\">Đăng nhập bằng Google</button><button id=\"authDeviceLogin\">Đăng nhập bằng mã TV</button><button id=\"authLogout\">Đăng" +
        " xuất</button></div><div class=\"sysrow\" id=\"deviceRow\" style=\"display:none\"><span class=\"lbl\">Mã TV</span><span class=\"url\" id=\"deviceCode\" style=\"font-size:30px;letter-spacing:5px;font-weight:700\"></span><button id=\"deviceOpen\" style=\"display:none\">Mở google.com/device</button></div><div class=\"sysrow\" id=\"deviceStatusRow\" style=\"display:none\"><span class=\"lbl\"></span><span class=\"url\" id=\"deviceStatus\"></span></div><h2>Pinggy Pro</h2><div class=\"sysrow\"><span class=\"lbl\">Token Pro</span><input type=\"password\" id=\"pgToken\" placeholder=\"Dán token Pro vào đây\"" +
        " autocomplete=\"off\" autocapitalize=\"off\" spellcheck=\"false\"><button id=\"pgTokenSave\">Lưu</button><button id=\"pgTokenClear\">Xóa token</button></div><div" +
        " class=\"sysrow\"><span class=\"lbl\">Trạng thái</span><span class=\"url\" id=\"pgProStatus\"></span></div><h2>Cloudflare WARP (đổi IP YouTube)</h2><div class=\"sysrow\"><span" +
        " class=\"lbl\">Trạng thái</span><span class=\"url\" id=\"warpStatus\"></span></div><div class=\"sysrow\"><span class=\"lbl\">WARP</span><button id=\"warpToggle\">Bật" +
        " WARP</button><button id=\"warpReconnect\">Đổi IP (WARP)</button></div><h2>Sửa lỗi video</h2><div class=\"sysrow\"><span class=\"lbl\">Link cũ / hết hạn</span><button" +
        " id=\"fixRefresh\">Lấy link mới</button></div><div class=\"sysrow\"><span class=\"lbl\">Chỉ còn 360p</span><button id=\"fix360\">Phát bản 360p</button></div><div" +
        " class=\"sysrow\"><span class=\"lbl\">Nguồn đang lỗi</span><button id=\"fixNext\">Đổi nguồn phát</button></div><div class=\"sysrow\"><span class=\"lbl\">Trình phát</span><button" +
        " id=\"fixRestartP\">Khởi động lại</button></div><div class=\"sysrow\"><span class=\"lbl\">Ứng dụng</span><button id=\"fixRestartA\">Khởi động lại</button></div></div></div><div" +
        " class=\"sheet\" id=\"plSheet\"><h3>Thêm vào playlist</h3><div id=\"plList\"></div><button class=\"plrow\" id=\"plClose\">Đóng</button></div><div id=\"toast\"></div><nav><div" +
        " class=\"in\"><button id=\"tabBtnSearch\" class=\"on\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" stroke-linecap=\"round\"><circle" +
        " cx=\"11\" cy=\"11\" r=\"6.5\"/><path d=\"M16 16l4.5 4.5\"/></svg><span class=\"lb\">Tìm bài</span></button><button id=\"tabBtnQueue\"><svg viewBox=\"0 0 24 24\" fill=\"none\"" +
        " stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 6.5h9.5M4 12h9.5M4 17.5h5\"/><path d=\"M15.8 14.6l5.7 3.4-5.7 3.4z\"" +
        " fill=\"currentColor\" stroke=\"none\"/></svg><span class=\"lb\">Hàng chờ</span><span class=\"bdg\" id=\"qBdg\" style=\"display:none\">0</span></button><button" +
        " id=\"tabBtnPl\"><svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"7\" cy=\"18\"" +
        " r=\"2.6\"/><circle cx=\"17.5\" cy=\"16\" r=\"2.6\"/><path d=\"M9.6 18V7.5L20.1 6v10\"/></svg><span class=\"lb\">Playlist</span></button><button id=\"tabBtnSettings\"><svg" +
        " viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"3\"/><path" +
        " d=\"M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0" +
        " 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0" +
        " 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51h.01a1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83" +
        " 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z\"/></svg><span class=\"lb\">Cài" +
        " đặt</span></button></div></nav><script>" + ThreeJsSrc.SRC + "</script><script>/* v1.0.29: Pinggy free chen trang Caution truoc moi request tu trinh duyet (ke ca /api/*) - fetch() nhan ve HTML, r.json() nem loi va" +
        " panel chet (loi v1.0.19). Shim nay boc window.fetch mot cho: neu body khong parse duoc JSON thi goi handshake (XHR GET + header X-Pinggy-No-Screen-Cookie + withCredentials) roi" +
        " thu lai request mot lan. Moi fetch/post cua panel deu di qua day. */if(window.fetch){(function(){var _f=window.fetch.bind(window);function hs(){try{var x=new" +
        " XMLHttpRequest();x.open('GET',location.href,true);x.withCredentials=true;x.setRequestHeader('X-Pinggy-No-Screen-Cookie','true');x.send()}catch(e){}}window.fetch=function(u,o){retu" +
        "rn _f(u,o).then(function(r){return r.clone().text().then(function(t){try{JSON.parse(t);return r}catch(e){hs();return new" +
        " Promise(function(res){setTimeout(res,1500)}).then(function(){return" +
        " _f(u,o)})}})});};hs()})();}document.addEventListener('copy',function(e){e.preventDefault()});document.addEventListener('contextmenu',function(e){e.preventDefault()});document.addE" +
        "ventListener('gesturestart',function(e){e.preventDefault()});document.addEventListener('dblclick',function(e){e.preventDefault()});/* v1.0.54: ripple phan hoi bam — chi them hieu" +
        " ung, khong chan vuot/click */document.addEventListener('pointerdown',function(e){try{var t=e.target&&e.target.closest?e.target.closest('button,.row,.plrow'):null;if(!t)return;var" +
        " r=t.getBoundingClientRect();var rw=r.width||44,rh=r.height||44;var s=document.createElement('span');s.className='rip';var" +
        " d=Math.max(rw,rh)*1.15;s.style.width=d+'px';s.style.height=d+'px';s.style.left=(e.clientX-r.left-d/2)+'px';s.style.top=(e.clientY-r.top-d/2)+'px';t.appendChild(s);setTimeout(funct" +
        "ion(){if(s.parentNode)s.parentNode.removeChild(s)},480)}catch(_){}});var $=function(id){return document.getElementById(id)};function fmt(s){s=Math.max(0,s|0);var" +
        " h=(s/3600)|0,m=((s%3600)/60)|0,x=s%60;return (h?h+':':'')+((h&&m<10)?'0':'')+m+':'+(x<10?'0':'')+x}function esc(t){var d=document.createElement('div');d.textContent=t||'';return" +
        " d.innerHTML}function post(path,data){var b=new URLSearchParams(data||{});return fetch(path,{method:'POST',body:b}).then(function(r){return r.json()})}function" +
        " itemRow(it,actions,opts){var d=document.createElement('div');d.className='row';d.innerHTML=(opts&&opts.drag?'<div class=\"drag\">'+IC_DRAG+'</div>':'')+'<img" +
        " src=\"'+esc(it.thumb)+'\"><div class=\"inf\"><div class=\"t\"><span class=\"mq\">'+esc(it.title)+'</span></div><div class=\"sub\"><div class=\"a\">'+esc(it.artist)+(it.duration?' ·" +
        " '+fmt(it.duration):'')+'</div></div></div>';var _mq=d.querySelector('.mq');if(_mq)_mq._orig=it.title;var acts=document.createElement('span');acts.className='acts';actions.forEach(function(a){var btn=document.createElement('button');if(a.icon)btn.innerHTML=a.icon;else" +
        " btn.textContent=a.label;if(a.label)btn.title=a.label;if(a.cls)btn.className=a.cls;btn.onclick=function(){a.fn(btn,d)};acts.appendChild(btn)});d.querySelector('.sub').appendChild(acts);if(opts&&(opts.swipeDel||opts.swipePl||opts.s" +
        "wipeEnq)){var w=document.createElement('div');w.className='swrap';var l1=document.createElement('div');l1.className='swlab" +
        " swl';l1.innerHTML=IC_TRASH+'<span>Xoá</span>';if(opts.swipeEnq&&!opts.swipeDel)l1.innerHTML=IC_ENQ+'<span>Thêm vào hàng chờ</span>';var" +
        " l2=document.createElement('div');l2.className='swlab swr';l2.innerHTML=IC_PL+'<span>Thêm" +
        " playlist</span>';if(!opts.swipeDel&&!opts.swipeEnq)l1.style.display='none';if(!opts.swipePl)l2.style.display='none';w.appendChild(l1);w.appendChild(l2);w.appendChild(d);addSwipe(d" +
        ",it,opts,l1,l2);return w}return d}function addSwipe(d,it,opts,L,R){var" +
        " sx=0,sy=0,dx=0,mode=0,act=false;d.addEventListener('pointerdown',function(e){if(e.target.closest('button')||e.target.closest('.drag'))return;sx=e.clientX;sy=e.clientY;dx=0;mode=0;" +
        "act=true;swiping=true;d.style.transition='';try{d.setPointerCapture(e.pointerId)}catch(_){}});d.addEventListener('pointermove',function(e){if(!act)return;var" +
        " mx=e.clientX-sx,my=e.clientY-sy;if(!mode){if(Math.abs(mx)>12&&Math.abs(mx)>Math.abs(my)){mode=1;d.classList.add('mq-pause')}else" +
        " if(Math.abs(my)>12){act=false;swiping=false;d.classList.remove('mq-pause');return}}if(mode===1){dx=mx;d.style.transform='translateX('+dx+'px)';if(L)L.style.opacity=dx>0?Math.min(1,dx/84):0;if(R)R.style.opacity=" +
        "dx<0?Math.min(1,-dx/84):0}});function end(){swiping=false;d.classList.remove('mq-pause');if(!act)return;act=false;d.style.transition='transform .18s';if(mode===1&&dx>84&&opts.swipeDel){var" +
        " idx=+(d.closest('.swrap')||d).dataset.idx;d.style.transform='translateX(105%)';setTimeout(function(){post('/api/control',{action:'remove',index:idx}).then(refresh)},170)}else" +
        " if(mode===1&&dx>84&&opts.swipeEnq){enqAdd(it,null,d);d.style.transform=''}else" +
        " if(mode===1&&dx<-84&&opts.swipePl){openPl(it);d.style.transform=''}else" +
        " d.style.transform='';if(L)L.style.opacity=0;if(R)R.style.opacity=0;dx=0;mode=0}d.addEventListener('pointerup',end);d.addEventListener('pointercancel',end)}function fitMarquee(t,force){try{var s=t.querySelector('.mq');if(!s)return;var txt=s._orig||s.textContent;if(t.classList.contains('mq-on')){if((s._w1||0)>t.clientWidth+1){if(force){var dur0=Math.min(20,Math.max(6,(s._w1||0)/40/0.7));t.style.setProperty('--mq-dur',dur0.toFixed(1)+'s')}return}s.textContent=txt;t.classList.remove('mq-on');t.style.removeProperty('--mq-dur');return}if(t.scrollWidth<=t.clientWidth+1)return;var w1=t.scrollWidth;s._w1=w1;var sep='\u00A0\u00A0\u00A0';s.textContent=txt+sep+txt+sep;t.classList.add('mq-on');var unit=(s.scrollWidth||w1*2)/2;var dur=Math.min(20,Math.max(6,unit/40/0.7));t.style.setProperty('--mq-dur',dur.toFixed(1)+'s')}catch(_){}}function fitAll(box,force){if(!box)return;var ts=box.querySelectorAll('.t');for(var i=0;i<ts.length;i++)fitMarquee(ts[i],force)}function setMqTitle(el,txt){var s=el.querySelector('.mq');if(!s){el.textContent=txt;return}if(s._orig===txt)return;s.textContent=txt;s._orig=txt;s._w1=0;el.classList.remove('mq-on');el.style.removeProperty('--mq-dur');fitMarquee(el)}function updCount(){var n=0;try{if($('chView').style.display!=='none')n=Object.keys(chSeen).length;else n=Object.keys(seenIds).length}catch(_){}$('resCount').textContent=n>0?n+' kết quả':''}var firstState=false;function" +
        " refresh(){fetch('/api/state').then(function(r){return r.json()}).then(function(s){var" +
        " c=s.current;vfxPlaying=!!s.playing;vfxHasCurrent=!!c;if(c){setMqTitle($('npTitle'),c.title||'');$('npArtist').textContent=c.artist||'';$('npQuality').textContent=(s.videoQuality||'')?((s.videoQuality||'')+' ·" +
        " '+(s.videoWidth||0)+'×'+(s.videoHeight||0)):'';$('npImg').src=c.thumb||'';curDur=s.duration||0;if(!seekDrag){$('progPos').textContent=fmt(s.position);$('progDur').textContent=fmt(" +
        "s.duration||c.duration||0);$('progFill').style.width=(s.duration>0?Math.min(100,s.position/s.duration*100):0)+'%'}}else{curDur=0;setMqTitle($('npTitle'),'Chưa phát bài" +
        " nào');$('npQuality').textContent='';$('progPos').textContent='0:00';$('progDur').textContent='0:00';$('progFill').style.width='0%'}var" +
        " hs=$('hdrStatus'),ht=$('hdrStatusTxt');if(s.playing){hs.className='status';ht.textContent='Đang phát'}else if(c){hs.className='status paused';ht.textContent='Đã" +
        " dừng'}else{hs.className='status paused';ht.textContent='Chưa" +
        " phát'}$('bPlay').innerHTML=s.playing?IC_PAUSE:IC_PLAY;if(!volDrag&&s.volume>=0){$('vol').value=s.volume;$('volVal').textContent=s.volume+'%'}var n=s.queue?s.queue.length:0;var" +
        " bdg=$('qBdg');bdg.textContent=n;bdg.style.display=n>0?'':'none';$('lanUrl').textContent=s.lanUrl||'';$('pgUrl').textContent=s.pinggyUrl?(s.pinggyUrl+'/panel'):'';if(!qDrag&&!swipi" +
        "ng){var q=$('queue');var qSig=(s.queue||[]).map(function(it){return it.id}).join(',')+'|'+s.index;if(q.dataset.qSig!==qSig){q.dataset.qSig=qSig;q.innerHTML='';if(!s.queue||!s.queue.length){q.innerHTML='<div class=\"empty\">Hàng chờ đang trống.</div>'}s.queue&&s.queue.forEach(function(it,i){var" +
        " row=itemRow(it,[{icon:IC_PLAY,label:i===s.index?'Đang" +
        " phát':'Phát',cls:i===s.index?'go':'',fn:function(){post('/api/control',{action:'jump',index:i}).then(refresh)}}],{drag:1,swipeDel:1,swipePl:1});row.dataset.idx=i;if(i===s.index)ro" +
        "w.className+=' now';q.appendChild(row)});fitAll(q)}}if(!firstState){firstState=true;var hs=$('hdrSpin');if(hs)hs.style.display='none'}}).catch(function(){if(!firstState){firstState=true;var hs=$('hdrSpin');if(hs)hs.style.display='none';$('hdrStatusTxt').textContent='Mất kết nối'}})}var curQ='',curType='all',curCont='',searchDone=false,searchBusy=false,seenIds={};function" +
        " showTab(w){$('tabSearch').style.display=w==='search'?'':'none';$('tabQueue').style.display=w==='queue'?'':'none';$('tabPl').style.display=w==='pl'?'':'none';$('tabSettings').style" +
        ".display=w==='settings'?'':'none';$('tabBtnSearch').className=w==='search'?'on':'';$('tabBtnQueue').className=w==='queue'?'on':'';$('tabBtnPl').className=w==='pl'?'on':'';$('tabBtn" +
        "Settings').className=w==='settings'?'on':'';if(w==='pl'){if(plOpenId)openPlist(plOpenId,plOpenName);else loadPlists()}if(w==='settings'){if(adminToken())updFoot();else" +
        " lockSettings();}var pid={search:'tabSearch',queue:'tabQueue',pl:'tabPl',settings:'tabSettings'}[w];var p=pid?$(pid):null;if(p){p.classList.remove('tabIn');void" +
        " p.offsetWidth;p.classList.add('tabIn');if(w==='search'){fitAll($('results'));fitAll($('chResults'));staggerRows($('results'))}else if(w==='queue'){fitAll($('queue'));staggerRows($('queue'))}}}function staggerRows(box){if(!box)return;var ch=box.children;for(var i=0;i<ch.length&&i<12;i++){var el=ch[i];el.classList.remove('row-in');void el.offsetWidth;el.style.animationDelay=(i*45)+'ms';el.classList.add('row-in')}}$('tabBtnSearch').onclick=function(){showTab('search')};$('tabBtnQueue').onclick=function(){showTab('queue')};$('tabBtnPl').onclick=functio" +
        "n(){showTab('pl')};$('tabBtnSettings').onclick=function(){showTab('settings')};function resultRow(it){return" +
        " itemRow(it,[{icon:IC_PLAY,label:'Phát',cls:'go flat',fn:function(){post('/api/playnow',it).then(refresh)}},{icon:IC_ENQ,label:'+" +
        " Chờ',cls:'flat enq',fn:function(btn,row){enqAdd(it,btn,row)}}],{swipePl:1,swipeEnq:1})}function channelRow(it){var sub=[it.subs||'',it.videoCount||''].filter(function(x){return" +
        " x}).join(' · ');var d=document.createElement('div');d.className='row chrow';d.innerHTML='<img src=\"'+esc(it.thumb)+'\"><div class=\"inf\"><div" +
        " class=\"t\"><span class=\"mq\">'+esc(it.title)+'</span></div><div class=\"a\">'+esc(sub)+'</div></div>';var _mq=d.querySelector('.mq');if(_mq)_mq._orig=it.title;var b=document.createElement('button');b.className='go txt';b.textContent='Xem" +
        " kênh';b.onclick=function(){openChannel(it)};d.appendChild(b);d.onclick=function(e){if(e.target.closest('button'))return;openChannel(it)};return d}function" +
        " loadPage(){if(searchBusy||searchDone||!curQ)return;searchBusy=true;var first=!curCont;var skels=[];if(!first){$('bMore').innerHTML='<span class=\"spin sm\"></span>Đang tải thêm…';for(var sk=0;sk<2;sk++){var" +
        " sd=document.createElement('div');sd.className='skel';$('results').appendChild(sd);skels.push(sd)}}$('searchSpin').style.display=first?'none':'';fetch('/api/search?q='+encodeURICom" +
        "ponent(curQ)+'&type='+curType+(curCont?'&continuation='+encodeURIComponent(curCont):'')).then(function(r){return" +
        " r.json()}).then(function(s){searchBusy=false;$('searchSpin').style.display='none';skels.forEach(function(x){if(x.parentNode)x.parentNode.removeChild(x)});if(!s.ok){if(first){searchDone=true" +
        ";$('bMore').style.display='none';$('results').innerHTML='<div class=\"empty\">'+(esc(s.error)||'Không tìm được.')+'</div>';}else{$('bMore').style.display='';$('bMore').textContent='Xem thêm kết quả'}return}curCont=s.continuation||'';var" +
        " box=$('results');if(first)box.innerHTML='';if(!s.results.length){searchDone=true;if(first)box.innerHTML='<div class=\"empty\">Không thấy kết quả" +
        " nào.</div>'}s.results.forEach(function(it){var" +
        " key=(it.kind||'video')+':'+it.id;if(seenIds[key])return;seenIds[key]=1;box.appendChild(it.kind==='channel'?channelRow(it):resultRow(it))});fitAll(box);updCount();searchDone=!curCont;$('bMore').style.dis" +
        "play=searchDone?'none':'';$('bMore').textContent='Xem thêm kết" +
        " quả'}).catch(function(){searchBusy=false;$('searchSpin').style.display='none';skels.forEach(function(x){if(x.parentNode)x.parentNode.removeChild(x)});$('bMore').textContent='Xem" +
        " thêm kết quả';if(first)$('results').innerHTML='<div class=\"empty\">Mất kết nối tới thiết bị.</div>'})}function extractId(t){var" +
        " m=t.match(/(?:youtube\\.com\\/(?:watch\\?[^\\s]*v=|shorts\\/|embed\\/|live\\/)|youtu\\.be\\/)([A-Za-z0-9_-]{11})/);if(m)return m[1];return" +
        " /^[A-Za-z0-9_-]{11}$/.test(t)?t:null}function doSearch(){var" +
        " q=$('q').value.trim();if(!q)return;if(extractId(q)){pasteLink(q,'now');return}curQ=q;curCont='';searchDone=false;seenIds={};closeChannel();$('results').innerHTML='<div class=\"loadrow\"><span class=\"spin sm\"></span>Đang tìm…</div>';$('bMore').style.display='none';loadPage()}document.querySelectorAll('#typeChips" +
        " button').forEach(function(b){b.onclick=function(){if(curType===b.dataset.t)return;curType=b.dataset.t;document.querySelectorAll('#typeChips" +
        " button').forEach(function(x){x.className=x.dataset.t===curType?'on':''});if(curQ)doSearch()}});var chId='',chCont='',chDone=false,chBusy=false,chSeen={};function" +
        " closeChannel(){$('chView').style.display='none';$('results').style.display='';$('bMore').style.display=searchDone?'none':'';$('moreSentinel').style.display='';var" +
        " r=$('results');r.classList.remove('tabIn');void r.offsetWidth;r.classList.add('tabIn');updCount();fitAll(r)}function" +
        " openChannel(it){chId=it.id;chCont='';chDone=false;chSeen={};$('chAvatar').src=it.thumb||'';$('chName').textContent=it.title||'';$('chSubs').textContent=[it.subs||'',it.videoCount|" +
        "|''].filter(function(x){return x}).join(' · ');$('chResults').innerHTML='<div class=\"loadrow\"><span class=\"spin sm\"></span>Đang tải" +
        " video…</div>';$('results').style.display='none';$('bMore').style.display='none';$('moreSentinel').style.display='none';$('chView').style.display='';$('chView').classList.remove('t" +
        "abIn');void $('chView').offsetWidth;$('chView').classList.add('tabIn');loadChPage()}function loadChPage(){if(chBusy||chDone||!chId)return;chBusy=true;var first=!chCont;var" +
        " cskels=[];if(!first){$('chMore').innerHTML='<span class=\"spin sm\"></span>Đang tải thêm…';for(var ck=0;ck<2;ck++){var" +
        " cd=document.createElement('div');cd.className='skel';$('chResults').appendChild(cd);cskels.push(cd)}}$('chSpin').style.display=first?'none':'';fetch('/api/channel/videos?channelId" +
        "='+encodeURIComponent(chId)+(chCont?'&continuation='+encodeURIComponent(chCont):'')).then(function(r){return" +
        " r.json()}).then(function(s){chBusy=false;$('chSpin').style.display='none';cskels.forEach(function(x){if(x.parentNode)x.parentNode.removeChild(x)});if(!s.ok){if(first){chDone=true;$('chMore'" +
        ").style.display='none';$('chResults').innerHTML='<div class=\"empty\">'+(esc(s.error)||'Không lấy được video của kênh.')+'</div>';}else{$('chMore').style.display='';$('chMore').textContent='Xem thêm video'}return}chCont=s.continuation||'';var" +
        " box=$('chResults');if(first)box.innerHTML='';if(!s.results.length){chDone=true;if(first)box.innerHTML='<div class=\"empty\">Kênh chưa có video" +
        " nào.</div>'}s.results.forEach(function(it){if(chSeen[it.id])return;chSeen[it.id]=1;box.appendChild(resultRow(it))});fitAll(box);updCount();chDone=!chCont;$('chMore').style.display=chDone?'none':'';$('ch" +
        "More').textContent='Xem thêm video'}).catch(function(){chBusy=false;$('chSpin').style.display='none';$('chMore').textContent='Xem thêm" +
        " video';if(first)$('chResults').innerHTML='<div class=\"empty\">Mất kết nối tới thiết" +
        " bị.</div>'})}$('chBack').onclick=function(){closeChannel()};$('chMore').onclick=loadChPage;function pasteLink(u,mode){var note=$('pasteNote');note.textContent='Đang lấy thông tin" +
        " video…';post('/api/paste',{url:u,mode:mode}).then(function(s){if(s.ok&&s.item){note.textContent=(mode==='now'?'▶ Đang phát: ':'🎶 Đã thêm vào hàng chờ:" +
        " ')+s.item.title;refresh()}else note.textContent=s.error||'Không xử lý được link này.'}).catch(function(){note.textContent='Mất kết nối tới thiết" +
        " bị.'})}$('bPastePlay').onclick=function(){var" +
        " u=$('q').value.trim();if(u){pasteLink(u,'now');$('q').value='';$('linkRow').style.display='none'}};$('bPasteQueue').onclick=function(){var" +
        " u=$('q').value.trim();if(u){pasteLink(u,'queue');$('q').value='';$('linkRow').style.display='none'}};$('q').addEventListener('input',function(){$('linkRow').style.display=extractI" +
        "d($('q').value.trim())?'':'none'});$('bMore').onclick=loadPage;var" +
        " scrollTick=false;window.addEventListener('scroll',function(){if(scrollTick)return;scrollTick=true;setTimeout(function(){scrollTick=false;var mp=document.querySelectorAll('.mq-pause');for(var mi=0;mi<mp.length;mi++)mp[mi].classList.remove('mq-pause');var el=$('moreSentinel');if(el){var" +
        " r=el.getBoundingClientRect();if(r.top<window.innerHeight+600&&r.bottom>0)loadPage()}var ce=$('chSentinel');if(ce&&$('chView').style.display!=='none'){var" +
        " cr=ce.getBoundingClientRect();if(cr.top<window.innerHeight+600&&cr.bottom>0)loadChPage()}},160)},{passive:true});if(window.IntersectionObserver){new" +
        " IntersectionObserver(function(e){if(e[0].isIntersecting)loadPage()},{rootMargin:'400px'}).observe($('moreSentinel'));new" +
        " IntersectionObserver(function(e){if(e[0].isIntersecting)loadChPage()},{rootMargin:'400px'}).observe($('chSentinel'))}var rzT=0,rzW=window.innerWidth;window.addEventListener('resize',function(){clearTimeout(rzT);rzT=setTimeout(function(){var w=window.innerWidth;if(w===rzW)return;rzW=w;fitAll($('results'),true);fitAll($('chResults'),true);fitAll($('queue'),true);fitMarquee($('npTitle'),true)},200)});$('q').addEventListener('keydown',function(e){if(e.key==='Ente" +
        "r')doSearch()});$('bPlay').onclick=function(){post('/api/control',{action:'toggle'}).then(refresh)};$('bNext').onclick=function(){post('/api/control',{action:'next'}).then(refresh)" +
        "};$('bPrev').onclick=function(){post('/api/control',{action:'prev'}).then(refresh)};$('bClearQueue').onclick=function(){if(!confirm('Dọn sạch toàn bộ hàng" +
        " chờ?'))return;post('/api/control',{action:'clear'}).then(refresh)};var" +
        " volDrag=false,volTimer=null;$('vol').addEventListener('input',function(){volDrag=true;$('volVal').textContent=$('vol').value+'%';clearTimeout(volTimer);volTimer=setTimeout(functio" +
        "n(){post('/api/control',{action:'volume',value:$('vol').value}).then(function(){volDrag=false;refresh()})},180)});var seekDrag=false,seekFrac=0,curDur=0;var" +
        " progEl=document.querySelector('.prog');function seekFracOf(e){var r=progEl.getBoundingClientRect();var f=(e.clientX-r.left)/r.width;return" +
        " f<0?0:f>1?1:f}progEl.addEventListener('pointerdown',function(e){if(curDur<=0)return;seekDrag=true;try{progEl.setPointerCapture(e.pointerId)}catch(_){}seekFrac=seekFracOf(e);$('pro" +
        "gFill').style.width=(seekFrac*100)+'%';$('progPos').textContent=fmt(seekFrac*curDur)});progEl.addEventListener('pointermove',function(e){if(!seekDrag)return;seekFrac=seekFracOf(e);" +
        "$('progFill').style.width=(seekFrac*100)+'%';$('progPos').textContent=fmt(seekFrac*curDur)});progEl.addEventListener('pointerup',function(e){if(!seekDrag)return;seekDrag=false;post" +
        "('/api/control',{action:'seek',pos:Math.round(seekFrac*curDur*1000)}).then(refresh)});progEl.addEventListener('pointercancel',function(){if(seekDrag){seekDrag=false;refresh()}});va" +
        "r SR=window.SpeechRecognition||window.webkitSpeechRecognition;var micBusy=false;function micFallback(){$('q').focus();alert('Trình duyệt này không cho trang web dùng mic trực" +
        " tiếp. Cách nói để tìm: chạm vào ô tìm kiếm rồi bấm nút mic trên bàn phím điện thoại (iPhone và Android đều" +
        " có).')};$('bMic').onclick=function(){if(!SR){micFallback();return}if(micBusy)return;micBusy=true;try{var r=new" +
        " SR();r.lang='vi-VN';r.continuous=false;r.interimResults=false;r.maxAlternatives=1;r.onresult=function(e){$('q').value=e.results[0][0].transcript;doSearch()};r.onend=function(){mic" +
        "Busy=false};r.onerror=function(ev){micBusy=false;if(ev.error==='not-allowed'||ev.error==='service-not-allowed'||ev.error==='audio-capture')micFallback()};r.start()}catch(_){micBusy" +
        "=false;micFallback()}};var IC_PLAY='<svg viewBox=\"0 0 22 22\" fill=\"currentColor\"><path d=\"M1 1v20l20-10z\"/></svg>',IC_PAUSE='<svg viewBox=\"0 0 22 22\"" +
        " fill=\"currentColor\"><rect x=\"1\" y=\"1\" width=\"6.4\" height=\"20\" rx=\"1.2\"/><rect x=\"14.6\" y=\"1\" width=\"6.4\" height=\"20\" rx=\"1.2\"/></svg>',IC_QTAB='<svg" +
        " viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 6.5h9.5M4 12h9.5M4 17.5h5\"/><path" +
        " d=\"M15.8 14.6l5.7 3.4-5.7 3.4z\" fill=\"currentColor\" stroke=\"none\"/></svg>',IC_ENQ='<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"" +
        " stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 6.5h9.5M4 12h9.5M4 17.5h5\"/><path d=\"M15.8 14.6l5.7 3.4-5.7 3.4z\" fill=\"currentColor\"" +
        " stroke=\"none\"/></svg>',IC_PL='<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path" +
        " d=\"M4 6.5h10M4 12h10M4 17.5h6\"/><path d=\"M17.8 14.8v6.4M14.6 18h6.4\"/></svg>',IC_TRASH='<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\"" +
        " stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M4 7h16M9 7V5a1.5 1.5 0 0 1 1.5-1.5h3A1.5 1.5 0 0 1 15 5v2M6.5 7l1 12A1.5 1.5 0 0 0 9 20.5h6a1.5 1.5 0 0 0" +
        " 1.5-1.5l1-12M10 11v6M14 11v6\"/></svg>',IC_DRAG='<svg viewBox=\"0 0 24 24\" fill=\"currentColor\"><circle cx=\"9\" cy=\"6.5\" r=\"1.7\"/><circle cx=\"15\" cy=\"6.5\"" +
        " r=\"1.7\"/><circle cx=\"9\" cy=\"12\" r=\"1.7\"/><circle cx=\"15\" cy=\"12\" r=\"1.7\"/><circle cx=\"9\" cy=\"17.5\" r=\"1.7\"/><circle cx=\"15\" cy=\"17.5\"" +
        " r=\"1.7\"/></svg>';var plItem=null,toastTimer=0;function toast(m,err){var" +
        " t=$('toast');t.textContent=m;t.classList.toggle('err',!!err);t.classList.add('show');clearTimeout(toastTimer);toastTimer=setTimeout(function(){t.classList.remove('show')},2600)}/* v1.0.63: them vao hang cho — nut thanh dau ✓ xanh ~1s, hang pulse 1 nhip, toast co ✓; loi thi toast do, khong im lang. */function enqAdd(it,btn,row){if(btn){btn.classList.add('enq-ok');btn.innerHTML='✓'}post('/api/enqueue',it).then(function(s){if(s&&!s.error){toast('Đã thêm vào hàng chờ ✓');if(row){row.classList.remove('enq-pulse');void row.offsetWidth;row.classList.add('enq-pulse')}vfxBurst(btn||row);refresh()}else toast('Không thêm được vào hàng chờ',true);if(btn)setTimeout(function(){btn.classList.remove('enq-ok');btn.innerHTML=IC_ENQ},1000)}).catch(function(){toast('Không thêm được vào hàng chờ',true);if(btn)setTimeout(function(){btn.classList.remove('enq-ok');btn.innerHTML=IC_ENQ},1000)})}function" +
        " openPl(it){plItem=it;$('plList').innerHTML='<div class=\"loadrow\"><span class=\"spin sm\"></span>Đang tải…</div>';$('plSheet').classList.add('open');fetch('/api/playlists').then(function(r){return" +
        " r.json()}).then(function(s){var box=$('plList');box.innerHTML='';(s.playlists||[]).forEach(function(pl){var" +
        " b=document.createElement('button');b.className='plrow';b.textContent=pl.name+' · '+pl.count+' bài';b.onclick=function(){addToPl(pl.id,'')};box.appendChild(b)});var" +
        " nb=document.createElement('button');nb.className='plrow';nb.textContent='＋ Tạo playlist mới';nb.onclick=function(){var n=prompt('Tên playlist" +
        " mới:');if(n)addToPl('new',n)};box.appendChild(nb)}).catch(function(){$('plList').innerHTML='<div class=\"note\">Không tải được danh sách playlist.</div>'})}function" +
        " addToPl(pid,name){if(!plItem)return;post('/api/playlist-add',{playlist:pid,name:name,id:plItem.id,title:plItem.title,artist:plItem.artist,thumb:plItem.thumb,duration:plItem.durati" +
        "on}).then(function(s){$('plSheet').classList.remove('open');toast(s&&s.ok?(s.added>0?'Đã thêm vào “'+s.name+'”':'Bài đã có trong “'+s.name+'”'):'Không thêm" +
        " được')})}$('plClose').onclick=function(){$('plSheet').classList.remove('open')};var qDrag=null,swiping=false;$('queue').addEventListener('pointerdown',function(e){var" +
        " h=e.target.closest?e.target.closest('.drag'):null;if(!h)return;var" +
        " row=h.closest('.swrap')||h.parentElement;e.preventDefault();try{h.setPointerCapture(e.pointerId)}catch(_){}qDrag={row:row,from:+row.dataset.idx,y0:e.clientY};row.classList.add('dr" +
        "agging')});document.addEventListener('pointermove',function(e){if(!qDrag)return;qDrag.row.style.transform='translateY('+(e.clientY-qDrag.y0)+'px)'});document.addEventListener('poin" +
        "terup',function(e){if(!qDrag)return;var row=qDrag.row,from=qDrag.from;row.style.transform='';row.classList.remove('dragging');var" +
        " rows=[].slice.call($('queue').children).filter(function(r){return r!==row});var to=0;rows.forEach(function(r){var" +
        " b=r.getBoundingClientRect();if(e.clientY>b.top+b.height/2)to++});qDrag=null;if(to!==from)post('/api/control',{action:'move',from:from,to:to}).then(refresh);else" +
        " refresh()});document.addEventListener('pointercancel',function(){if(qDrag){qDrag.row.style.transform='';qDrag.row.classList.remove('dragging');qDrag=null;refresh()}});var" +
        " plOpenId=null,plOpenName='';function loadPlists(){$('plists').innerHTML='<div class=\"loadrow\"><span class=\"spin sm\"></span>Đang tải…</div>';fetch('/api/playlists').then(function(r){return r.json()}).then(function(s){var box=$('plists');box.innerHTML='';var" +
        " arr=s.playlists||[];if(!arr.length)box.innerHTML='<div class=\"empty\">Chưa có playlist nào. Bấm nút bên dưới để tạo mới, hoặc vuốt trái một bài rồi thêm vào" +
        " playlist.</div>';arr.forEach(function(pl){var b=document.createElement('button');b.className='plrow';b.textContent=pl.name+' · '+pl.count+'" +
        " bài';b.onclick=function(){openPlist(pl.id,pl.name)};box.appendChild(b)});staggerRows(box)}).catch(function(){$('plists').innerHTML='<div class=\"empty\">Mất kết nối tới thiết" +
        " bị.</div>'})}function openPlist(id,name){plOpenId=id;plOpenName=name||'';$('plHome').style.display='none';$('plDetail').style.display='';$('plName').textContent=plOpenName;$('plTr" +
        "acks').innerHTML='<div class=\"loadrow\"><span class=\"spin sm\"></span>Đang tải…</div>';fetch('/api/playlist?id='+encodeURIComponent(id)).then(function(r){return" +
        " r.json()}).then(function(s){if(!s.ok){$('plTracks').innerHTML='<div class=\"empty\">Không mở được playlist này.</div>';return}plOpenName=s.name;$('plName').textContent=s.name;var" +
        " box=$('plTracks');box.innerHTML='';if(!s.items||!s.items.length)box.innerHTML='<div class=\"empty\">Playlist đang" +
        " trống.</div>';(s.items||[]).forEach(function(it){box.appendChild(itemRow(it,[{icon:IC_PLAY,label:'Phát',cls:'go',fn:function(){post('/api/playnow',it).then(refresh)}},{icon:IC_TRA" +
        "SH,label:'Xoá khỏi playlist',fn:function(){post('/api/playlist-remove',{playlist:plOpenId,id:it.id}).then(function(r){if(r&&r.ok){toast('Đã xoá khỏi" +
        " playlist');openPlist(plOpenId,plOpenName)}else toast('Không xoá được')})}}]))});staggerRows(box)}).catch(function(){$('plTracks').innerHTML='<div class=\"empty\">Mất kết nối tới thiết" +
        " bị.</div>'})}$('plBack').onclick=function(){plOpenId=null;$('plDetail').style.display='none';$('plHome').style.display='';loadPlists()};$('bPlNew').onclick=function(){var" +
        " n=prompt('Tên playlist mới:');if(!n)return;post('/api/playlist-create',{name:n}).then(function(s){if(s&&s.ok){toast('Đã tạo playlist mới');loadPlists()}else toast('Không tạo" +
        " được')})};$('bPlPlayAll').onclick=function(){if(!plOpenId)return;post('/api/playlist-play',{playlist:plOpenId,index:0}).then(function(s){if(s&&s.ok){toast('Đang phát" +
        " playlist');refresh()}else toast('Playlist đang" +
        " trống')})};$('bPlEnqAll').onclick=function(){if(!plOpenId)return;post('/api/playlist-enqueue',{playlist:plOpenId}).then(function(s){if(s&&s.ok){toast('Đã thêm '+s.count+' bài vào" +
        " hàng chờ');refresh()}else toast('Không thêm được')})};$('bPlDel').onclick=function(){if(!plOpenId)return;if(!confirm('Xoá playlist" +
        " này?'))return;post('/api/playlist-delete',{playlist:plOpenId}).then(function(s){if(s&&s.ok){plOpenId=null;$('plDetail').style.display='none';$('plHome').style.display='';loadPlist" +
        "s();toast('Đã xoá playlist')}else toast('Không xoá được')})};function updFoot(){if(!adminToken())return;pgProStatus();authStatus();fetch('/api/state').then(function(r){return" +
        " r.json()}).then(function(s){var us=s.updateState||'none';var ut=us==='downloading'?'đang tải':us==='ready'?'đã tải xong — đang tự cài đặt':us==='checking'?'đang kiểm" +
        " tra':us==='error'?'lỗi, sẽ thử lại sau':us==='grant'?'cần cấp quyền cài đặt trong Cài đặt':'';$('upd').textContent=(s.autoUpdate?'Bật':'Tắt')+(s.updateAvailable?' • có bản" +
        " '+s.updateVersion+(ut?' — '+ut:''):ut?' •" +
        " '+ut:'');if(s.videoQualityPref&&$('qualitySel')&&document.activeElement!==$('qualitySel'))$('qualitySel').value=s.videoQualityPref;if(s.qrPos&&$('qrPosSel')&&document.activeElement!==$('qrPosSel'))$('qrPosSel').value=s.qrPos;if(s.qrSize!==undefined&&$('qrSizeRange')&&document.activeElement!==$('qrSizeRange')){$('qrSizeRange').value=s.qrSize;$('qrSizeVal').textContent=s.qrSize+'dp'}if(s.qrPad!==undefined&&$('qrPadRange')&&document.activeElement!==$('qrPadRange')){$('qrPadRange').value=s.qrPad;$('qrPadVal').textContent=s.qrPad+'dp'}if(s.warpState!==undefined){$('warpStatus').text" +
        "Content=(s.warpEnabled?'Bật':'Tắt')+' · '+(s.warpState||'off')+(s.warpIp?' · IP '+s.warpIp:'')+(s.warpError?' ·" +
        " '+s.warpError:'');warpOn=!!s.warpEnabled;$('warpToggle').textContent=warpOn?'Tắt WARP':'Bật WARP';}}).catch(function(){})}/* v1.0.48: Settings password gate — the Settings tab" +
        " stays locked until the admin password is entered once per browser tab (sessionStorage). postAdmin() sends X-Admin-Token on settings mutations; a 401 re-locks the tab. */ function" +
        " adminToken(){try{return sessionStorage.getItem('adminToken')||''}catch(e){return ''}} function" +
        " lockSettings(){$('settingsBody').style.display='none';$('settingsLocked').style.display='';try{sessionStorage.removeItem('adminToken')}catch(e){}} function" +
        " unlockSettings(){$('settingsLocked').style.display='none';$('settingsBody').style.display='';updFoot()} function postAdmin(path,data){var b=new URLSearchParams(data||{});return" +
        " fetch(path,{method:'POST',body:b,headers:{'X-Admin-Token':adminToken()}}).then(function(r){if(r.status===401){lockSettings();return{ok:false,message:'Hết phiên — đăng nhập" +
        " lại'}}return r.json()}).catch(function(){return{ok:false,message:'Mất kết nối tới thiết bị.'}})} /* v1.0.37: Sua loi video (thu cong) — cac nut o tab Cai dat goi /api/fix, tra ve" +
        " {ok,message} de toast. */function fixBtn(id,action,cfm){$(id).onclick=function(){if(cfm&&!confirm(cfm))return;postAdmin('/api/fix',{action:action}).then(function(s){toast(s&&s.mes" +
        "sage?s.message:(s&&s.ok?'Xong':'Không làm" +
        " được'))})}}fixBtn('fixRefresh','refresh');fixBtn('fix360','force360');fixBtn('fixNext','nextsource');fixBtn('fixRestartP','restartplayer');fixBtn('fixRestartA','restartapp','Khởi" +
        " động lại ứng dụng? Hàng chờ vẫn giữ nguyên.');/* v1.0.39: Pinggy Pro token — masked input, the value is never rendered back. */function" +
        " pgProStatus(){fetch('/api/pinggy/token').then(function(r){return r.json()}).then(function(s){$('pgProStatus').textContent=s.hasToken?'Đã có token Pro — link cố định':'Chưa có" +
        " token (đang dùng miễn phí)'}).catch(function(){})}$('pgTokenSave').onclick=function(){var t=$('pgToken').value.trim();if(!t){toast('Chưa nhập" +
        " token');return}postAdmin('/api/pinggy/token',{token:t}).then(function(s){toast(s&&s.message?s.message:(s&&s.ok?'Đã lưu':'Không lưu" +
        " được'));$('pgToken').value='';pgProStatus();if(s&&s.ok)setTimeout(function(){fetch('/api/state').then(function(r){return r.json()}).then(function(st){if(st.pinggyUrl){toast('Link" +
        " cố định: '+st.pinggyUrl+'/panel');refresh()}else toast('Chưa có link mới — thử lại sau vài" +
        " giây')}).catch(function(){})},4000)})};$('pgTokenClear').onclick=function(){if(!confirm('Xóa token Pro và quay lại bản miễn" +
        " phí?'))return;postAdmin('/api/pinggy/token',{token:''}).then(function(s){toast(s&&s.message?s.message:'Đã xóa');$('pgToken').value='';pgProStatus();setTimeout(refresh,2500)})};/*" +
        " v1.0.43: Dang nhap YouTube bang OAuth (client Google Cloud RIENG cua anh ay) — dang nhap tren trang cua Google trong trinh duyet that cua dien thoai, KHONG go mat khau Google vao" +
        " day bao gio. */function authStatus(){fetch('/api/state').then(function(r){return r.json()}).then(function(s){var t='Chưa đăng nhập';if(s.authSignedIn)t='Đã đăng nhập ·" +
        " '+(s.authAccount||'');else if(s.authExpired)t='Hết hạn — đăng nhập lại';$('authStatus').textContent=t}).catch(function(){})}$('authSecretSave').onclick=function(){var" +
        " id=$('authClientId').value.trim(),sec=$('authClientSecret').value.trim();if(!id||!sec){toast('Nhập đủ Client ID và Client" +
        " secret');return}postAdmin('/api/auth/secret',{client_id:id,client_secret:sec}).then(function(s){toast(s&&s.message?s.message:(s&&s.ok?'Đã lưu':'Không lưu" +
        " được'));$('authClientId').value='';$('authClientSecret').value='';authStatus()})};$('authLogin').onclick=function(){var" +
        " w=null;try{w=window.open('about:blank','_blank')}catch(e){w=null}fetch('/api/auth/url').then(function(r){return" +
        " r.json()}).then(function(s){if(s&&s.ok&&s.url){if(w&&!w.closed){w.location=s.url}else{location.href=s.url}}else{if(w)try{w.close()}catch(e){}toast(s&&s.message?s.message:'Chưa" +
        " nhập Client ID/secret')}}).catch(function(){if(w)try{w.close()}catch(e){}toast('Mất kết nối tới thiết bị.')})};/* v1.0.61: dang nhap YouTube bang ma TV (device flow, RFC 8628) — khong can Client ID/secret, khong can redirect URI: box hien ma, user nhap ma tai google.com/device, panel tu poll cho toi khi Google bao da duyet. */var devicePollT=null,deviceUrl='';function deviceStopPoll(){if(devicePollT){clearTimeout(devicePollT);devicePollT=null}}function devicePollOnce(iv){devicePollT=setTimeout(function(){fetch('/api/auth/device/status').then(function(r){return r.json()}).then(function(st){if(!st||!st.status){devicePollOnce(iv);return}if(st.status==='pending'){devicePollOnce(Math.max(5,parseInt(st.interval||iv/1000,10))*1000);return}devicePollT=null;if(st.status==='authorized'){$('deviceStatus').textContent='Đã đăng nhập · '+(st.account||'');toast('Đã đăng nhập YouTube');authStatus();setTimeout(function(){$('deviceRow').style.display='none';$('deviceStatusRow').style.display='none'},4000)}else if(st.status==='denied'){$('deviceStatus').textContent='Đã từ chối trên trang Google — bấm lại để lấy mã mới.'}else if(st.status==='expired'){$('deviceStatus').textContent='Mã đã hết hạn — bấm lại để lấy mã mới.'}else{$('deviceStatus').textContent='Lỗi đăng nhập — bấm lại để lấy mã mới.'}}).catch(function(){devicePollOnce(iv)})},iv)}$('authDeviceLogin').onclick=function(){var w=null;try{w=window.open('about:blank','_blank')}catch(e){w=null}deviceStopPoll();post('/api/auth/device/start',{}).then(function(s){if(!(s&&s.ok&&s.user_code)){if(w)try{w.close()}catch(e){}toast(s&&s.message?s.message:'Không lấy được mã TV');return}deviceUrl=s.verification_url_complete||s.verification_url||'https://www.google.com/device';$('deviceCode').textContent=s.user_code;$('deviceRow').style.display='';$('deviceStatusRow').style.display='';$('deviceStatus').textContent='Nhập mã này trên trang Google vừa mở, rồi chờ…';if(w&&!w.closed){w.location=deviceUrl}else{$('deviceOpen').style.display=''}devicePollOnce(Math.max(5,parseInt(s.interval||5,10))*1000)}).catch(function(){if(w)try{w.close()}catch(e){}toast('Mất kết nối tới thiết bị.')})};$('deviceOpen').onclick=function(){if(deviceUrl){var w2=null;try{w2=window.open(deviceUrl,'_blank')}catch(e){w2=null}if(!w2)location.href=deviceUrl}};$('authLogout').onclick=function(){if(!confirm('Đăng xuất tài khoản" +
        " YouTube?'))return;postAdmin('/api/auth/signout',{}).then(function(s){toast(s&&s.message?s.message:'Đã đăng xuất');authStatus()})}; /* v1.0.48: admin login + quality setting. */" +
        " $('adminLoginBtn').onclick=function(){var p=$('adminPass').value;if(!p){toast('Nhập mật" +
        " khẩu');return}post('/api/admin/login',{password:p}).then(function(s){if(s&&s.ok&&s.token){try{sessionStorage.setItem('adminToken',s.token)}catch(e){}$('adminPass').value='';unlock" +
        "Settings()}else toast('Sai mật khẩu')}).catch(function(){toast('Mất kết nối tới thiết bị.')})};$('qualitySel').onchange=function(){var" +
        " q=$('qualitySel').value;postAdmin('/api/quality',{quality:q}).then(function(s){toast(s&&s.ok?('Đã lưu chất lượng: '+(s.quality||q)):(s&&s.message?s.message:'Không lưu" +
        " được'))})};/* v1.0.62: QR noi — vi tri (4 goc), co (32-128dp), vien trang (0-16dp). Gui ca 3 gia tri moi lan; server giu lai gia tri cu neu thieu. */function qrSave(){var p=$('qrPosSel').value,sz=parseInt($('qrSizeRange').value,10),pd=parseInt($('qrPadRange').value,10);if(isNaN(sz))sz=64;if(isNaN(pd))pd=4;postAdmin('/api/qrsettings',{pos:p,size:sz,pad:pd}).then(function(s){toast(s&&s.ok?'Đã lưu mã QR':(s&&s.message?s.message:'Không lưu được'))})}$('qrPosSel').onchange=function(){qrSave()};$('qrSizeRange').oninput=function(){$('qrSizeVal').textContent=$('qrSizeRange').value+'dp'};$('qrSizeRange').onchange=function(){qrSave()};$('qrPadRange').oninput=function(){$('qrPadVal').textContent=$('qrPadRange').value+'dp'};$('qrPadRange').onchange=function(){qrSave()};$('updTgl').onclick=function(){postAdmin('/api/update',{action:'toggle'}).then(updFoot)};/* v1.0.40: kiem tra cap nhat ngay + mo man hinh Tro nang tren TV de bat" +
        " AutoInstall (chi bat mot lan). */$('updCheck').onclick=function(){toast('Đang kiểm tra bản" +
        " mới…');postAdmin('/api/update/check',{}).then(function(s){toast(s&&s.message?s.message:(s&&s.ok?'Đang kiểm tra':'Không kiểm tra" +
        " được'));updFoot()})};$('updAcc').onclick=function(){postAdmin('/api/update',{action:'accessibility'}).then(function(s){toast('Đã mở Cài đặt → Trợ năng trên TV — bật “Karaoke" +
        " Auto-Install”')})};/* v1.0.46: upload APK truc tiep vao box qua Pinggy (khong can Vercel/Downloader). */$('updUpload').onclick=function(){var" +
        " f=$('updFile').files[0];if(!f){toast('Chọn file APK trước');return}$('updUploadStatus').textContent='Đang tải lên…';var fd=new" +
        " FormData();fd.append('apk',f);fetch('/api/update/upload',{method:'POST',body:fd,headers:{'X-Admin-Token':adminToken()}}).then(function(r){if(r.status===401){lockSettings();return{" +
        "ok:false,error:'Hết phiên — đăng nhập lại'}}return r.json()}).then(function(s){if(s&&s.ok){$('updUploadStatus').textContent='Đã nhận bản '+s.versionName+' ('+s.bytes+' byte) —" +
        " đang mở màn hình cài đặt';toast('Đã nhận file cập nhật')}else{$('updUploadStatus').textContent='Lỗi: '+(s&&s.error?s.error:'Không tải lên được');toast('Không tải lên" +
        " được')}updFoot()}).catch(function(){$('updUploadStatus').textContent='Mất kết nối tới thiết bị.';toast('Mất kết nối tới thiết" +
        " bị.')})};$('ovOn').onclick=function(){postAdmin('/api/overlay',{action:'enable'}).then(updFoot)};$('ovOff').onclick=function(){postAdmin('/api/overlay',{action:'disable'}).then(up" +
        "dFoot)};$('pgRe').onclick=function(){postAdmin('/api/pinggy',{action:'restart'}).then(function(){setTimeout(updFoot,2500)})};/* v1.0.51: Cloudflare WARP — Bật/Tắt + Đổi IP" +
        " (reconnect tunnel, IP mới cho YouTube). */var" +
        " warpOn=false;$('warpToggle').onclick=function(){postAdmin('/api/warp',{action:warpOn?'disable':'enable'}).then(function(s){toast(s&&s.message?s.message:(s&&s.ok?'Xong':'Không làm" +
        " được'));updFoot()})};$('warpReconnect').onclick=function(){postAdmin('/api/warp',{action:'reconnect'}).then(function(s){toast(s&&s.message?s.message:(s&&s.ok?'Đang đổi" +
        " IP…':'Không đổi được'));updFoot()})};/* v1.0.64: VFX three.js — 1 canvas nen (#vfx) + 1 renderer, DPR cap 1.5, dung khi tab an. Hat 3D (moi hat phase rieng, parallax nhe khi keo), equalizer sau the .now (nhay theo thoi gian thuc khi dang phat, dung yen khi tam dung), confetti no khi them vao hang cho (enqAdd), aurora sau header. Chi dung vat lieu chuan cua three.js (PointsMaterial/MeshBasicMaterial + texture ve bang canvas) — khong shader tu viet. Fallback nen phang neu khong co WebGL; ton trong prefers-reduced-motion; cong tac trong Cai dat. */var vfxPlaying=false,vfxHasCurrent=false,vfxOn=true,vfxReady=false,vfxRAF=0;var vfxRenderer=null,vfxScene=null,vfxCam=null,vfxPts=null,vfxPtsBase=null,vfxDotTex=null;var vfxEqBars=[],vfxAur=[],vfxConfetti=[],vfxT0=0,vfxTime=0,vfxLastNow=0;var vfxScrollY=0,vfxCamY=0,vfxW=390,vfxH=844;function vfxPref(){try{return localStorage.getItem('vfx3d')||'1'}catch(e){return '1'}}function vfxSetPref(v){try{localStorage.setItem('vfx3d',v?'1':'0')}catch(e){}}function vfxReduced(){try{return window.matchMedia&&window.matchMedia('(prefers-reduced-motion: reduce)').matches}catch(e){return false}}function vfxGlowTex(){var c=document.createElement('canvas');c.width=64;c.height=64;var g=c.getContext('2d');var gr=g.createRadialGradient(32,32,0,32,32,32);gr.addColorStop(0,'rgba(255,255,255,1)');gr.addColorStop(0.4,'rgba(255,255,255,0.5)');gr.addColorStop(1,'rgba(255,255,255,0)');g.fillStyle=gr;g.fillRect(0,0,64,64);return new THREE.CanvasTexture(c)}function vfxSW(sx,sy,z){var v=new THREE.Vector3((sx/vfxW)*2-1,-(sy/vfxH)*2+1,0.5);v.unproject(vfxCam);var d=v.clone().sub(vfxCam.position).normalize();var k=(z-vfxCam.position.z)/d.z;return vfxCam.position.clone().add(d.multiplyScalar(k))}function vfxLayout(){var i;var nowEl=document.querySelector('.now');var r=nowEl?nowEl.getBoundingClientRect():null;if(r){var yC=r.top+r.height/2;var a=vfxSW(r.left+4,yC,-90),b=vfxSW(r.right-4,yC,-90);var w=(b.x-a.x)/vfxEqBars.length;for(i=0;i<vfxEqBars.length;i++){var bar=vfxEqBars[i];bar.position.set(a.x+w*(i+0.5),a.y,-90);bar.userData.w=Math.max(2,w*0.55)}}var hd=document.querySelector('header');var hr=hd?hd.getBoundingClientRect():null;if(hr){for(i=0;i<vfxAur.length;i++){var au=vfxAur[i];var p=vfxSW(vfxW/2,hr.top+hr.height/2,-220);au.position.set(p.x,p.y,-220);au.userData.bx=p.x}}}function vfxStart(){if(vfxReady||typeof THREE==='undefined')return;var cv=$('vfx');if(!cv)return;if(vfxRenderer){cv.style.display='';vfxReady=true;vfxT0=performance.now();vfxTime=0;vfxLastNow=vfxT0;vfxTick();return}vfxEqBars=[];vfxAur=[];vfxConfetti=[];var renderer;try{renderer=new THREE.WebGLRenderer({canvas:cv,alpha:true,antialias:false,powerPreference:'low-power'})}catch(e){cv.style.display='none';return}if(!renderer||!renderer.getContext()){cv.style.display='none';return}cv.style.display='';vfxRenderer=renderer;vfxW=window.innerWidth;vfxH=window.innerHeight;renderer.setPixelRatio(Math.min(window.devicePixelRatio||1,1.5));renderer.setSize(vfxW,vfxH);renderer.setClearColor(0x000000,0);var scene=new THREE.Scene();vfxScene=scene;var cam=new THREE.PerspectiveCamera(60,vfxW/vfxH,1,2000);cam.position.set(0,0,600);vfxCam=cam;vfxDotTex=vfxGlowTex();var N=320;var pos=new Float32Array(N*3);var col=new Float32Array(N*3);var base=new Float32Array(N*3);var pal=[[1,0.23,0.34],[1,0.56,0.64],[0.7,0.68,1],[0.49,0.83,0.99],[1,0.82,0.4]];var vh=2*600*Math.tan(30*Math.PI/180),vw=vh*(vfxW/vfxH);var ph=[],fx=[],fy=[],ax=[],ay=[];for(var i=0;i<N;i++){var x=(Math.random()-0.5)*(vw+80),y=(Math.random()-0.5)*(vh+80),z=-260+Math.random()*320;base[i*3]=x;base[i*3+1]=y;base[i*3+2]=z;pos[i*3]=x;pos[i*3+1]=y;pos[i*3+2]=z;var c=pal[i%pal.length];var b=0.25+Math.random()*0.4;col[i*3]=c[0]*b;col[i*3+1]=c[1]*b;col[i*3+2]=c[2]*b;ph.push(Math.random()*Math.PI*2);fx.push(0.15+Math.random()*0.5);fy.push(0.12+Math.random()*0.45);ax.push(4+Math.random()*14);ay.push(4+Math.random()*12)}var g=new THREE.BufferGeometry();g.setAttribute('position',new THREE.BufferAttribute(pos,3));g.setAttribute('color',new THREE.BufferAttribute(col,3));vfxPts=new THREE.Points(g,new THREE.PointsMaterial({size:7,map:vfxDotTex,transparent:true,depthWrite:false,blending:THREE.AdditiveBlending,vertexColors:true,sizeAttenuation:true}));vfxPtsBase={base:base,ph:ph,fx:fx,fy:fy,ax:ax,ay:ay,n:N};scene.add(vfxPts);var geo=new THREE.BoxGeometry(1,1,1);for(var j=0;j<18;j++){var m=new THREE.Mesh(geo,new THREE.MeshBasicMaterial({color:new THREE.Color().setHSL(0.95-j*0.012,0.85,0.6),transparent:true,opacity:0.4,depthWrite:false}));m.visible=false;scene.add(m);vfxEqBars.push(m)}var ac=document.createElement('canvas');ac.width=256;ac.height=128;var ag=ac.getContext('2d');var gr2=ag.createRadialGradient(128,64,0,128,64,128);gr2.addColorStop(0,'rgba(255,255,255,0.9)');gr2.addColorStop(1,'rgba(255,255,255,0)');ag.fillStyle=gr2;ag.fillRect(0,0,256,128);var atex=new THREE.CanvasTexture(ac);var a1=new THREE.Mesh(new THREE.PlaneGeometry(560,220),new THREE.MeshBasicMaterial({map:atex,color:0xff3b57,transparent:true,opacity:0.12,blending:THREE.AdditiveBlending,depthWrite:false}));var a2=new THREE.Mesh(new THREE.PlaneGeometry(480,190),new THREE.MeshBasicMaterial({map:atex,color:0x7d6bff,transparent:true,opacity:0.10,blending:THREE.AdditiveBlending,depthWrite:false}));scene.add(a1);scene.add(a2);vfxAur=[a1,a2];vfxLayout();vfxReady=true;vfxT0=performance.now();vfxTime=0;vfxLastNow=vfxT0;vfxTick()}function vfxTick(){if(!vfxReady)return;vfxRAF=requestAnimationFrame(vfxTick);var now=performance.now();var dt=Math.min(0.05,(now-vfxLastNow)/1000);vfxLastNow=now;vfxTime+=dt;var t=vfxTime;var target=-vfxScrollY*0.05;vfxCamY+=(target-vfxCamY)*0.06;vfxCam.position.y=vfxCamY;vfxCam.position.x=vfxCamY*0.3;var B=vfxPtsBase;var p=vfxPts.geometry.attributes.position.array;for(var i=0;i<B.n;i++){p[i*3]=B.base[i*3]+Math.sin(t*B.fx[i]+B.ph[i])*B.ax[i];p[i*3+1]=B.base[i*3+1]+Math.cos(t*B.fy[i]+B.ph[i]*1.7)*B.ay[i]}vfxPts.geometry.attributes.position.needsUpdate=true;vfxPts.rotation.z=Math.sin(t*0.02)*0.02;for(var j=0;j<vfxEqBars.length;j++){var bar=vfxEqBars[j];bar.visible=vfxHasCurrent;if(vfxHasCurrent&&vfxPlaying){var h=5+26*Math.abs(Math.sin(t*2.3+j*0.65))*(0.55+0.45*Math.sin(t*1.13+j*1.9));bar.scale.set(bar.userData.w||8,h,1)}}for(var k=0;k<vfxAur.length;k++){var au=vfxAur[k];au.position.x=(au.userData.bx||0)+Math.sin(t*0.07+k*2.1)*30;au.material.opacity=0.09+0.05*(0.5+0.5*Math.sin(t*0.11+k*2.4));au.rotation.z=Math.sin(t*0.05+k)*0.06}for(var c=vfxConfetti.length-1;c>=0;c--){var s=vfxConfetti[c];s.age+=dt;if(s.age>=s.life){vfxScene.remove(s.sp);s.sp.material.dispose();vfxConfetti.splice(c,1);continue}s.vy-=260*dt;s.sp.position.x+=s.vx*dt;s.sp.position.y+=s.vy*dt;s.sp.material.opacity=1-s.age/s.life;s.sp.material.rotation+=s.spin*dt;var sc=s.sp.scale.x*(1-0.25*dt);s.sp.scale.set(sc,sc,1)}vfxRenderer.render(vfxScene,vfxCam)}function vfxBurst(el){if(!vfxReady||!el||!vfxDotTex)return;var r=el.getBoundingClientRect();if(!r.width&&!r.height)return;var p=vfxSW(r.left+r.width/2,r.top+r.height/2,-30);var pal=[0xff3b57,0xff8fa3,0x7dd3fc,0xb3adff,0xffd166,0x22c55e];for(var i=0;i<34;i++){var mat=new THREE.SpriteMaterial({map:vfxDotTex,color:pal[i%pal.length],transparent:true,depthWrite:false});var sp=new THREE.Sprite(mat);var s0=6+Math.random()*7;sp.scale.set(s0,s0,1);sp.position.copy(p);vfxScene.add(sp);var a=Math.random()*Math.PI*2,spd=60+Math.random()*170;vfxConfetti.push({sp:sp,vx:Math.cos(a)*spd,vy:Math.abs(Math.sin(a))*spd*0.9+60,life:1.0+Math.random()*0.5,age:0,spin:(Math.random()-0.5)*8})}}function vfxStop(){if(vfxRAF)cancelAnimationFrame(vfxRAF);vfxRAF=0;vfxReady=false;for(var i=0;i<vfxConfetti.length;i++){try{if(vfxScene)vfxScene.remove(vfxConfetti[i].sp);vfxConfetti[i].sp.material.dispose()}catch(e){}}vfxConfetti=[];var cv=$('vfx');if(cv)cv.style.display='none'}function vfxTglUi(){var b=$('vfxTgl'),s=$('vfxState');if(b)b.textContent=vfxOn?'Tắt hiệu ứng 3D':'Bật hiệu ứng 3D';if(s)s.textContent=vfxOn?'Đang bật':'Đã tắt'}function vfxSetOn(on){vfxOn=on;vfxSetPref(on);vfxTglUi();if(on)vfxStart();else vfxStop()}function vfxResize(){if(!vfxReady)return;vfxW=window.innerWidth;vfxH=window.innerHeight;vfxCam.aspect=vfxW/vfxH;vfxCam.updateProjectionMatrix();vfxRenderer.setSize(vfxW,vfxH);vfxLayout()}function vfxInit(){vfxOn=vfxPref()==='1'&&!vfxReduced();vfxTglUi();var b=$('vfxTgl');if(b)b.onclick=function(){vfxSetOn(!vfxOn)};document.addEventListener('visibilitychange',function(){if(document.hidden){if(vfxRAF){cancelAnimationFrame(vfxRAF);vfxRAF=0}}else if(vfxReady&&vfxOn){vfxLastNow=performance.now();if(!vfxRAF)vfxTick()}});window.addEventListener('resize',function(){vfxResize()});window.addEventListener('scroll',function(){vfxScrollY=window.scrollY||0},{passive:true});if(vfxOn)vfxStart()}vfxInit();refresh();updFoot();setInterval(refresh,2500);setInterval(updFoot,15000);</script></div></body></html>\n";
    /** TV stage (served at /stage): bare transparent page, exactly like the
     * original Gathin stage — zero UI on the TV, video fullscreen from the
     * SurfaceView behind the transparent WebView; all controls live on the
     * phone panel (/panel). No script: nothing on the stage needs JS. */
    private static final String STAGE_HTML =
        "<!DOCTYPE html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<title>Karaoke YouTube</title><style>html,body{margin:0;padding:0;background:transparent;height:100%;overflow:hidden}</style></head><body></body></html>";
}
