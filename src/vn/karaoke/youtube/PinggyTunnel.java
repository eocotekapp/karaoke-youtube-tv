package vn.karaoke.youtube;

import android.content.Context;
import android.content.SharedPreferences;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pinggy tunnel — PURE-JAVA SSH (JSch 0.2.x, mwiede fork), in-process,
 * NO cloudflared binary, NO Termux, NO extra process. Replaces TunnelManager.
 *
 * NOTE (2026-11-27): JSch 0.1.55 (2018) was REMOVED — it only offers ssh-rsa
 * (SHA-1) host-key algorithms, and Pinggy's modern SSH server refuses them:
 * every connect failed with "Algorithm negotiation fail". The mwiede fork
 * 0.2.9 offers rsa-sha2-256/512, ssh-ed25519, ecdsa and curve25519 KEX,
 * same package (com.jcraft.jsch) and same API, drop-in replacement.
 *
 * Free Pinggy: tunnel dies after ~60 min and the URL is random each time, so this
 * class auto-reconnects (scheduled re-dial at ~55 min, plus reconnect on drop)
 * and always reports the CURRENT public URL to listeners.
 *
 * v1.0.39: Pinggy Pro — with a token stored in SharedPreferences the
 * tunnel connects as &lt;token&gt;@pro.pinggy.io; the dashboard assigns a
 * persistent subdomain to the token, so the URL survives restarts
 * (and a custom domain can CNAME to it). The token is NEVER logged,
 * NEVER hard-coded, and NEVER leaves the box.
 *
 * How it works: SSH to a.pinggy.io / free.pinggy.io port 443, request remote
 * forwarding -R0:localhost:8792, read the printed https://<name>.pinggy.link
 * URL from the shell channel output. No account/token needed for the free tier.
 * Optional basic-auth: Pinggy encodes it in the SSH username as b:user:pass.
 */
public class PinggyTunnel {
    public interface Listener {
        void onUrl(String url);
        void onState(String state);
    }

    // Pinggy's REAL free-tier URL formats (measured 2026-11-27 with a live ssh test):
    //   https://<random>.run.pinggy-free.link
    //   https://<random>.free.pinggy.net
    // (NOT https://<random>.pinggy.link as first assumed — that regex matched
    // nothing, so the tunnel sat in "waiting-url" forever and no QR ever showed.
    // The dashboard link https://dashboard.pinggy.io must NOT match.)
    private static final Pattern URL_RE = Pattern.compile(
            "https://[a-z0-9.-]+\\.(a\\.pinggy\\.link|pinggy-free\\.link|free\\.pinggy\\.net|pinggy\\.link)");
    private static final long RECONNECT_BEFORE_MS = 55L * 60 * 1000; // free tier dies ~60 min
    private static final long RETRY_BASE_MS = 10 * 1000;

    private final Context ctx;
    private final Listener listener;
    private volatile Thread worker;
    private volatile boolean wantRun = false;
    private volatile String publicUrl = "";
    private volatile String state = "off";

    public PinggyTunnel(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    public boolean isEnabled() {
        return ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .getBoolean("enabled", true);
    }
    public void setEnabled(boolean on) {
        ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .edit().putBoolean("enabled", on).apply();
        if (on) start(); else stop();
    }
    public String getAuthUser() {
        return ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .getString("authUser", "");
    }
    public String getAuthPass() {
        return ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .getString("authPass", "");
    }
    public void setAuth(String user, String pass) {
        ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .edit().putString("authUser", user == null ? "" : user)
                .putString("authPass", pass == null ? "" : pass).apply();
    }
    /** v1.0.39: Pinggy Pro token — stored in SharedPreferences
     * (private mode) ONLY, entered at runtime on the box. It is NEVER
     * hard-coded, NEVER logged, and NEVER sent to the panel or the
     * log uploader. Empty = free tier. */
    public boolean hasProToken() {
        return !ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .getString("proToken", "").isEmpty();
    }
    private String getProToken() {
        return ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .getString("proToken", "");
    }
    /** Store (or clear, when empty) the Pro token and restart the
     * tunnel so the new tier takes effect immediately. */
    public void setProToken(String token) {
        String t = token == null ? "" : token.trim();
        ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE)
                .edit().putString("proToken", t).apply();
        StartupLog.log("Pinggy Pro token " + (t.isEmpty() ? "da xoa" : "da luu"));
        stop();
        start();
    }
    public String getPublicUrl() { return publicUrl; }
    public String getState() { return state; }

    /** v1.0.51: WARP — JSch creates its TCP socket inside
     * Session.connect() with no hook, so protect() the socket at
     * creation time (when WARP is already up) and keep a reference so
     * WarpManager can protect the EXISTING socket when WARP comes up
     * later. Without this the Pinggy control channel would be routed
     * into the WARP tunnel and die with it. Best-effort: a failed
     * protect() never fails the connect. */
    private volatile Socket currentSocket;
    private final SocketFactory socketFactory = new SocketFactory() {
        @Override public Socket createSocket(String host, int port) throws IOException, java.net.UnknownHostException {
            Socket s = new Socket();
            currentSocket = s;
            try {
                WarpManager w = WarpManager.get();
                if (w != null) w.protectSocket(s);
            } catch (Exception ignored) { }
            s.connect(new InetSocketAddress(host, port), 20000);
            return s;
        }
        @Override public InputStream getInputStream(Socket socket) throws IOException { return socket.getInputStream(); }
        @Override public OutputStream getOutputStream(Socket socket) throws IOException { return socket.getOutputStream(); }
    };

    /** The socket of the current SSH session (null when disconnected)
     * — WarpManager protects it when the tunnel comes up. */
    public Socket getCurrentSocket() { return currentSocket; }

    private void setState(String s) {
        state = s;
        // Full telemetry: every tunnel state is logged, and the important
        // ones (online / any error) are uploaded immediately so Mesu sees
        // the tunnel health without anyone screenshotting the stage.
        StartupLog.log("Pinggy: " + s + (publicUrl.isEmpty() ? "" : " " + publicUrl));
        if ("online".equals(s) || s.startsWith("error")) LogUploader.send("PINGGY");
        if (listener != null) listener.onState(s);
    }

    public synchronized void start() {
        if (!isEnabled()) { setState("disabled"); return; }
        if (worker != null && worker.isAlive()) return;
        wantRun = true;
        worker = new Thread(new Runnable() {
            @Override public void run() { runLoop(); }
        }, "pinggy-tunnel");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        wantRun = false;
        Thread w = worker;
        worker = null;
        if (w != null) w.interrupt();
        publicUrl = "";
        setState("off");
    }

    private void runLoop() {
        long retryDelay = RETRY_BASE_MS;
        while (wantRun) {
            long startedAt = System.currentTimeMillis();
            try {
                setState("connecting");
                runOneSession();
                // runOneSession returns on disconnect or on the 55-min re-dial
                retryDelay = RETRY_BASE_MS;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                StartupLog.log("Pinggy LOI: " + e);
                setState("error: " + (e.getMessage() == null ? "ssh failed" : e.getMessage()));
            }
            if (!wantRun) break;
            // If the session lived almost the full 55 min, re-dial immediately;
            // otherwise back off a little before retrying.
            long lived = System.currentTimeMillis() - startedAt;
            long wait = lived > RECONNECT_BEFORE_MS - 60 * 1000 ? 2000 : retryDelay;
            retryDelay = Math.min(retryDelay * 2, 120 * 1000);
            try { Thread.sleep(wait); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
        }
        setState("off");
    }

    private void runOneSession() throws Exception {
        SharedPreferences p = ctx.getSharedPreferences("karaoke_pinggy", Context.MODE_PRIVATE);
        // v1.0.39: Pro — same JSch path, authenticated: the token is the
        // SSH username and the host is pro.pinggy.io; the persistent
        // subdomain is assigned to the token in the Pinggy dashboard,
        // not by any flag here. The token is NEVER logged.
        boolean pro = hasProToken();
        String host = pro ? "pro.pinggy.io" : p.getString("host", "free.pinggy.io");
        String user = "free";
        if (pro) user = getProToken();
        else {
            String au = getAuthUser(), ap = getAuthPass();
            if (!au.isEmpty()) user = "b:" + au + ":" + ap; // Pinggy basic-auth flag in username
        }
        StartupLog.log("Pinggy: " + (pro ? "Pro" : "free"));
        JSch jsch = new JSch();
        Session session = jsch.getSession(user, host, 443);
        session.setSocketFactory(socketFactory); // v1.0.51: protect() the socket from WARP routing
        session.setConfig("StrictHostKeyChecking", "no");
        session.setConfig("ServerAliveInterval", "30");
        session.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive");
        session.setPassword(""); // free tier: no password; server accepts the session for forwarding
        session.connect(20000);
        try {
            session.setPortForwardingR(0, "127.0.0.1", RemoteServer.PORT);
            // Open a shell channel: Pinggy prints the public URL on it.
            ChannelShell ch = (ChannelShell) session.openChannel("shell");
            ch.setPty(false);
            BufferedReader in = new BufferedReader(new InputStreamReader(ch.getInputStream(), "UTF-8"));
            ch.connect(10000);
            setState("waiting-url");
            // Pro tunnels have no 60-min timeout, so the scheduled
            // re-dial is 24 h; free tier keeps the 55-min re-dial.
            long sessionStart = System.currentTimeMillis();
            long deadline = sessionStart + (pro ? 24L * 60 * 60 * 1000 : RECONNECT_BEFORE_MS);
            String line;
            boolean gotUrl = false;
            while (wantRun && System.currentTimeMillis() < deadline && !Thread.currentThread().isInterrupted()) {
                if (!session.isConnected()) break;
                if (in.ready()) {
                    line = in.readLine();
                    if (line == null) break;
                    // Log every shell line: if Pinggy changes its URL format
                    // again, the log shows the real lines instead of silence.
                    StartupLog.log("Pinggy out: " + line);
                    Matcher m = URL_RE.matcher(line);
                    if (m.find()) {
                        publicUrl = m.group();
                        gotUrl = true;
                        setState("online");
                        if (listener != null) listener.onUrl(publicUrl);
                    }
                } else {
                    // keep the session alive; check deadline every 500 ms
                    try { Thread.sleep(500); } catch (InterruptedException ie) { throw ie; }
                    if (!gotUrl && System.currentTimeMillis() > sessionStart + 30000) {
                        // no URL after 30 s: give up this session, retry
                        break;
                    }
                }
            }
            try { ch.disconnect(); } catch (Exception ignored) { }
        } finally {
            try { session.disconnect(); } catch (Exception ignored) { }
            currentSocket = null; // v1.0.51: session over — no socket to protect
        }
        publicUrl = "";
        if (wantRun) setState("reconnecting");
    }
}
