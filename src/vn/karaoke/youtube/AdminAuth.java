package vn.karaoke.youtube;

import android.content.Context;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * v1.0.48: password gate for the panel Settings tab.
 *
 * The user chose the default password himself, and it lives in
 * exactly ONE place: the DEFAULT_ADMIN_PASSWORD constant below.
 * It is never written to a log, a report, a test file, a git commit
 * message, or any API reply. The stored password (SharedPreferences
 * "karaoke_prefs", key "admin_password") defaults to that constant;
 * there is no change-password UI in this build.
 *
 * POST /api/admin/login {password} -> {ok:true, token} on a match,
 * {ok:false} otherwise. The token is a random UUID kept ONLY in
 * this process's memory (a restart forgets every session) with a
 * 24 h expiry. The panel keeps it in sessionStorage and sends it
 * as header X-Admin-Token on settings mutations; the server checks
 * it with isValid(). Token values are never logged or echoed.
 *
 * NOTE (honest limitation, same as the Pinggy Pro token pattern):
 * the tunnel terminates TLS, so the password crosses the tunnel as
 * form data exactly like every other panel POST. This gate keeps
 * casual visitors out of Settings; it is not a substitute for
 * transport security, and the user was told the panel has no
 * password at all until now.
 */
public class AdminAuth {
    /** v1.0.48: the user-chosen default admin password for the panel
     * Settings tab. ONE constant, the only place the default lives. */
    public static final String DEFAULT_ADMIN_PASSWORD = "admin";
    private static final String PREFS = "karaoke_prefs";
    private static final String KEY_PASSWORD = "admin_password";
    /** Admin sessions live 24 h. */
    private static final long SESSION_MS = 24L * 60 * 60 * 1000;

    private final Context ctx;
    /** token -> expiry ms. In-memory only; guarded by this. */
    private final Map<String, Long> sessions = new HashMap<>();

    public AdminAuth(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    private String storedPassword() {
        try {
            String p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_PASSWORD, DEFAULT_ADMIN_PASSWORD);
            if (p == null || p.isEmpty()) return DEFAULT_ADMIN_PASSWORD;
            return p;
        } catch (Exception e) {
            return DEFAULT_ADMIN_PASSWORD;
        }
    }

    /** Check a password; on success mint a 24 h session token.
     * Returns the token, or null on a wrong/empty password. The
     * comparison is constant-time; nothing is logged. */
    public synchronized String login(String password) {
        if (password == null || password.isEmpty()) return null;
        String want = storedPassword();
        boolean ok = false;
        try {
            ok = MessageDigest.isEqual(
                    password.getBytes("UTF-8"), want.getBytes("UTF-8"));
        } catch (Exception ignored) { }
        if (!ok) return null;
        pruneLocked();
        String token = UUID.randomUUID().toString();
        sessions.put(token, System.currentTimeMillis() + SESSION_MS);
        return token;
    }

    /** True when the token is a live (unexpired) admin session. */
    public synchronized boolean isValid(String token) {
        if (token == null || token.isEmpty()) return false;
        pruneLocked();
        Long exp = sessions.get(token);
        return exp != null && exp.longValue() > System.currentTimeMillis();
    }

    private void pruneLocked() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Long>> it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().longValue() <= now) it.remove();
        }
    }
}
