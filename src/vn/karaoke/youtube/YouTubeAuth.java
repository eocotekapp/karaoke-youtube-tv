package vn.karaoke.youtube;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.CookieManager;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import org.json.JSONObject;

/**
 * v1.0.36: YouTube sign-in with the USER'S OWN account session.
 *
 * v1.0.43 adds a SECOND session source: OAuth with the user's OWN
 * Google Cloud client (his own client_id/secret, entered at runtime
 * in the panel — never in source, never in the APK, never logged).
 * The user signs in on Google's own page in his phone's REAL browser
 * (panel "Đăng nhập bằng Google" -> GET /api/auth/url -> Google ->
 * redirect to /api/auth/callback on the box, which exchanges the code
 * for tokens). The app never sees the password or 2FA, and NO password
 * form exists anywhere in the panel (a password typed into the
 * unauthenticated panel would cross the Pinggy edge in plaintext —
 * rejected in the v1.0.43 research). Tokens are stored ENCRYPTED
 * (AndroidKeyStore AES/GCM, same helper as the cookies) and used as
 * "Authorization: Bearer" on the signed-in WEB/TVHTML5 player calls
 * only (YoutubeApi.fetchSignedIn). Bearer is NEVER sent on the
 * ANDROID client (it rejects Bearer 400) and NEVER with any other
 * app's client (YouTube TV / SmartTube device flow stays banned).
 *
 * How it works (v1.0.36, unchanged):
 * the user signs into his own Google/YouTube account on Google's own
 * sign-in page, inside the app's WebView on the TV (KaraokeActivity's
 * sign-in WebView). The app never sees the password or 2FA. After
 * sign-in, the youtube.com session cookies are read from
 * android.webkit.CookieManager and stored ENCRYPTED (AndroidKeyStore
 * AES/GCM) + used as a plain Cookie header + SAPISIDHASH on InnerTube
 * calls — exactly the way yt-dlp authenticates with --cookies.
 *
 * HARD RULES (the v1.0.36 SmartTube attempt was blocked for this):
 * NEVER use/scrape/copy/hard-code/probe/embed any other app's OAuth
 * client_id/client_secret (incl. YouTube TV's / SmartTube's). NEVER call
 * the OAuth device-code or token endpoints with anyone else's client.
 * NEVER use the device-code flow. The ONLY credentials here are the
 * user's own session (cookies, or his own Cloud client's tokens).
 *
 * Session source is pluggable: {@link SessionSource} is the seam — the
 * cookie session (v1.0.36) and the OAuth session (v1.0.43) are the two
 * implementations; setSessionSource() swaps them. Only ONE source is
 * active at a time; OAuth wins when its tokens exist.
 *
 * SAPISIDHASH (verified against yt-dlp's public source,
 * yt_dlp/extractor/youtube/_base.py::_generate_sapisidhash_header,
 * corroborated by the yt-dlp-rust README and MeeTube §6):
 *   header = "SAPISIDHASH <unix_ts>_<sha1_hex>"
 *   sha1 input = "<unix_ts> <SAPISID> https://www.youtube.com"
 * Sent together with Cookie + "X-Origin: https://www.youtube.com"
 * (+ "X-Goog-AuthUser: 0", "X-Youtube-Bootstrap-Logged-In: true").
 * No "Authorization: Bearer ..." is ever sent on the cookie path —
 * ANDROID player rejects Bearer 400 (research §3), and yt-dlp uses
 * cookies, not OAuth Bearer.
 *
 * Sign-in signal: the LOGIN_INFO cookie. MeeTube §6: the SAPISIDHASH
 * header requires LOGIN_INFO to be present. Cookie VALUES are never
 * logged — only cookie NAMES. OAuth token VALUES are never logged
 * either — only the account email (shown in the panel anyway).
 */
public class YouTubeAuth {
    private static final String PREFS = "yt_auth";
    private static final String KEY_BLOB = "cookies_enc";
    private static final String KEY_ACCOUNT = "account_name";
    private static final String KEYSTORE_ALIAS = "karaoke_yt_auth";
    private static final String SAPISID_ORIGIN = "https://www.youtube.com";

    // ---------- v1.0.43: OAuth (own Cloud client) ----------
    private static final String KEY_OAUTH_BLOB = "oauth_enc";
    private static final String KEY_OAUTH_CLIENT = "oauth_client_enc";
    private static final String OAUTH_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String OAUTH_REVOKE_URL = "https://oauth2.googleapis.com/revoke";
    private static final String OAUTH_USERINFO_URL = "https://openidconnect.googleapis.com/v1/userinfo";
    private static final String OAUTH_SCOPE = "openid email https://www.googleapis.com/auth/youtube.readonly";
    /** Refresh when the access token has less than this left. */
    private static final long REFRESH_MARGIN_MS = 60 * 1000;

    /** Pluggable session source. Cookie session (v1.0.36) and OAuth
     * session (v1.0.43) implement it; only one is active at a time. */
    public interface SessionSource {
        /** Short name for logs/status, e.g. "cookie". */
        String name();
        boolean isSignedIn();
        /** Full "Cookie:" header value, or null. */
        String cookieHeader();
        /** Raw SAPISID value (for SAPISIDHASH), or null. */
        String sapisid();
        /** Clear the in-memory session (storage is the caller's job). */
        void signOut();
    }

    /** The only session source in v1.0.36: the user's own cookies,
     * captured from his own sign-in in the TV WebView. */
    private static class CookieSession implements SessionSource {
        private final String cookieHeader;
        private final String sapisid;
        private final boolean signedIn;
        CookieSession(String cookieHeader, Map<String, String> cookies) {
            this.cookieHeader = cookieHeader;
            // yt-dlp falls back to __Secure-3PAPISID when SAPISID is
            // absent (yt-dlp issue #393); the hash input is identical.
            String s = cookies.get("SAPISID");
            if (s == null || s.isEmpty()) s = cookies.get("__Secure-3PAPISID");
            this.sapisid = s;
            // LOGIN_INFO is the logged-in marker (MeeTube §6); SID+SAPISID
            // alone is accepted as a weaker fallback.
            this.signedIn = cookies.containsKey("LOGIN_INFO")
                    || (cookies.containsKey("SID") && sapisid != null && !sapisid.isEmpty());
        }
        @Override public String name() { return "cookie"; }
        @Override public boolean isSignedIn() { return signedIn; }
        @Override public String cookieHeader() { return cookieHeader; }
        @Override public String sapisid() { return sapisid; }
        @Override public void signOut() { /* fields are final; the holder drops the reference */ }
    }

    /** v1.0.43: the user's own Google Cloud client OAuth session.
     * Tokens come from Google's token endpoint (authorization-code
     * exchange on /api/auth/callback, or a refresh) — never from any
     * other app's client. All fields final; a refresh swaps in a NEW
     * OAuthSession. Signed in = a refresh token exists, or an access
     * token that has not expired yet. */
    private static class OAuthSession implements SessionSource {
        private final String accessToken;
        private final String refreshToken;
        private final long expiryMs;
        private final String email;
        OAuthSession(String accessToken, String refreshToken, long expiryMs, String email) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiryMs = expiryMs;
            this.email = email == null ? "" : email;
        }
        @Override public String name() { return "oauth"; }
        @Override public boolean isSignedIn() {
            if (refreshToken != null && !refreshToken.isEmpty()) return true;
            return accessToken != null && !accessToken.isEmpty()
                    && System.currentTimeMillis() < expiryMs;
        }
        @Override public String cookieHeader() { return null; } // Bearer, not cookies
        @Override public String sapisid() { return null; }
        @Override public void signOut() { /* holder drops the reference */ }
        String accessToken() { return accessToken; }
        String refreshToken() { return refreshToken; }
        long expiryMs() { return expiryMs; }
        String email() { return email; }
    }

    private static volatile YouTubeAuth instance;
    private volatile Context appCtx;
    private volatile SessionSource session;
    private volatile boolean loaded = false;
    private volatile String accountName = "";
    // v1.0.43: the user's own OAuth client (runtime only, encrypted in
    // prefs — never in source, never in the APK, never logged).
    private volatile String oauthClientId = "";
    private volatile String oauthClientSecret = "";
    // v1.0.43: set when a refresh fails with invalid_grant (revoked /
    // expired) so the panel can say "Hết hạn — đăng nhập lại".
    private volatile boolean authExpired = false;

    // v1.0.36: Premium probe (instrument only — NEVER gates playback).
    // Set by YoutubeApi.resolveSignedIn() from the signed-in player
    // response: ads present? usable streams? Set once per video.
    private volatile boolean probePremiumLikely = false;
    private volatile String probeSummary = "";
    private volatile String probeVideoId = "";

    public static YouTubeAuth getInstance() { return getInstance(null); }
    public static synchronized YouTubeAuth getInstance(Context ctx) {
        if (instance == null) instance = new YouTubeAuth();
        if (ctx != null) instance.appCtx = ctx.getApplicationContext();
        if (instance.appCtx == null) instance.appCtx = StartupLog.appContext();
        if (instance.appCtx != null && !instance.loaded) instance.loadStored();
        return instance;
    }

    /** Swap the session source. v1.0.43: the OAuth flow sets an
     * OAuthSession here after the code exchange. */
    public synchronized void setSessionSource(SessionSource s) { session = s; }
    public String sessionSourceName() {
        SessionSource s = session;
        return s == null ? "none" : s.name();
    }

    /** v1.0.43: account email for the panel status line — the OAuth
     * email when the OAuth session is active, else the cookie account
     * name (may be empty). Never a token. */
    public String authAccount() {
        SessionSource s = session;
        if (s instanceof OAuthSession) return ((OAuthSession) s).email();
        return accountName();
    }

    /** v1.0.43: true when the OAuth refresh failed (invalid_grant) and
     * the user must sign in again. Cleared on the next successful
     * OAuth sign-in. */
    public boolean isAuthExpired() { return authExpired; }

    /** v1.0.43: is the user's own OAuth client configured (both id and
     * secret present)? */
    public boolean hasOAuthClient() {
        return oauthClientId != null && !oauthClientId.isEmpty()
                && oauthClientSecret != null && !oauthClientSecret.isEmpty();
    }

    /** v1.0.43: store the user's own OAuth client (from the panel,
     * POST /api/auth/secret). Encrypted in prefs, kept in memory.
     * Empty id clears it. The values are NEVER logged or echoed. */
    public synchronized void setOAuthClient(String clientId, String clientSecret) {
        if (clientId == null) clientId = "";
        if (clientSecret == null) clientSecret = "";
        clientId = clientId.trim();
        clientSecret = clientSecret.trim();
        oauthClientId = clientId;
        oauthClientSecret = clientSecret;
        try {
            if (appCtx != null) {
                if (clientId.isEmpty()) {
                    appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .edit().remove(KEY_OAUTH_CLIENT).apply();
                } else {
                    JSONObject o = new JSONObject();
                    o.put("client_id", clientId);
                    o.put("client_secret", clientSecret);
                    String blob = encrypt(o.toString());
                    if (blob != null) {
                        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                                .edit().putString(KEY_OAUTH_CLIENT, blob).apply();
                    }
                }
            }
        } catch (Exception ignored) { }
        StartupLog.log("Dang nhap: " + (clientId.isEmpty()
                ? "da xoa client OAuth" : "da luu client OAuth"));
    }

    /** v1.0.43: the Google authorization URL for the panel to open in
     * the user's REAL phone browser. Null when no client is configured.
     * access_type=offline so Google returns a refresh token;
     * prompt=consent so a refresh token is returned on every grant
     * (Google only returns one on the FIRST grant otherwise). */
    public String buildAuthUrl(String redirectUri, String state) {
        String cid = oauthClientId;
        if (cid == null || cid.isEmpty() || redirectUri == null || redirectUri.isEmpty()
                || state == null || state.isEmpty()) return null;
        try {
            return OAUTH_AUTH_URL
                    + "?client_id=" + URLEncoder.encode(cid, "UTF-8")
                    + "&redirect_uri=" + URLEncoder.encode(redirectUri, "UTF-8")
                    + "&response_type=code"
                    + "&scope=" + URLEncoder.encode(OAUTH_SCOPE, "UTF-8")
                    + "&access_type=offline&prompt=consent"
                    + "&include_granted_scopes=true"
                    + "&state=" + URLEncoder.encode(state, "UTF-8");
        } catch (Exception e) { return null; }
    }

    /** v1.0.43: exchange the authorization code for tokens (called by
     * /api/auth/callback). Stores the tokens encrypted, activates the
     * OAuth session, and returns true on success. Never logs the code
     * or any token value — only the HTTP outcome. */
    public synchronized boolean finishOAuth(String code, String redirectUri) {
        String cid = oauthClientId;
        String csec = oauthClientSecret;
        if (cid == null || cid.isEmpty() || csec == null || csec.isEmpty()
                || code == null || code.isEmpty() || redirectUri == null || redirectUri.isEmpty()) {
            StartupLog.log("Dang nhap: doi code LOI (thieu client/code)");
            return false;
        }
        try {
            String body = "grant_type=authorization_code"
                    + "&code=" + URLEncoder.encode(code, "UTF-8")
                    + "&redirect_uri=" + URLEncoder.encode(redirectUri, "UTF-8")
                    + "&client_id=" + URLEncoder.encode(cid, "UTF-8")
                    + "&client_secret=" + URLEncoder.encode(csec, "UTF-8");
            JSONObject r = postForm(OAUTH_TOKEN_URL, body);
            if (r == null) {
                StartupLog.log("Dang nhap: doi code LOI (khong doc duoc tra loi)");
                return false;
            }
            String access = r.optString("access_token", "");
            String refresh = r.optString("refresh_token", "");
            long expiresIn = r.optLong("expires_in", 3600);
            if (access.isEmpty()) {
                StartupLog.log("Dang nhap: doi code LOI (Google khong tra access_token"
                        + (r.has("error") ? ": " + r.optString("error") : "") + ")");
                return false;
            }
            String email = emailFromIdToken(r.optString("id_token", ""));
            if (email.isEmpty()) email = fetchUserinfoEmail(access);
            long expiry = System.currentTimeMillis() + Math.max(60, expiresIn) * 1000;
            if (!storeOAuthTokens(access, refresh, expiry, email)) {
                // Keystore unavailable: session works for this process
                // lifetime only, like the cookie path. Never plaintext.
                StartupLog.log("Dang nhap: doi code OK (chi trong phien nay — khong luu duoc keystore)");
            }
            session = new OAuthSession(access, refresh, expiry, email);
            authExpired = false;
            setAccountName(email);
            StartupLog.log("Dang nhap: doi code OK");
            StartupLog.log("Dang nhap: OK (oauth, " + email + ")");
            return true;
        } catch (Exception e) {
            String m = e.getMessage();
            if (m != null && m.length() > 120) m = m.substring(0, 120);
            StartupLog.log("Dang nhap: doi code LOI: " + m);
            return false;
        }
    }

    /** v1.0.43: a fresh access token for "Authorization: Bearer".
     * Refreshes when less than 60 s is left. Null when no OAuth
     * session or the refresh failed (the caller then proceeds without
     * auth and the anonymous ladder takes over). */
    public String bearerToken() {
        SessionSource s = session;
        if (!(s instanceof OAuthSession)) return null;
        if (!ensureFreshToken()) return null;
        SessionSource s2 = session;
        if (!(s2 instanceof OAuthSession)) return null;
        return ((OAuthSession) s2).accessToken();
    }

    /** v1.0.43: refresh the access token when it is about to expire.
     * No-op (true) when the token still has > 60 s left. */
    public boolean ensureFreshToken() {
        SessionSource s = session;
        if (!(s instanceof OAuthSession)) return false;
        OAuthSession o = (OAuthSession) s;
        if (System.currentTimeMillis() < o.expiryMs() - REFRESH_MARGIN_MS) return true;
        return refreshOAuthToken();
    }

    /** v1.0.43: force a refresh now (used by ensureFreshToken and by
     * YoutubeApi's single 401 retry). Returns true when a valid access
     * token is available afterwards. On invalid_grant the session is
     * cleared and authExpired is set — the user must sign in again. */
    public synchronized boolean refreshOAuthToken() {
        SessionSource s = session;
        if (!(s instanceof OAuthSession)) return false;
        OAuthSession o = (OAuthSession) s;
        String refresh = o.refreshToken();
        String cid = oauthClientId;
        String csec = oauthClientSecret;
        if (refresh == null || refresh.isEmpty() || cid == null || cid.isEmpty()
                || csec == null || csec.isEmpty()) {
            clearOAuthSession();
            authExpired = true;
            StartupLog.log("Dang nhap: phien het han — can dang nhap lai");
            return false;
        }
        try {
            String body = "grant_type=refresh_token"
                    + "&refresh_token=" + URLEncoder.encode(refresh, "UTF-8")
                    + "&client_id=" + URLEncoder.encode(cid, "UTF-8")
                    + "&client_secret=" + URLEncoder.encode(csec, "UTF-8");
            JSONObject r = postForm(OAUTH_TOKEN_URL, body);
            if (r == null) return false; // network error — keep the old session, retry later
            String access = r.optString("access_token", "");
            if (access.isEmpty()) {
                // invalid_grant (revoked / expired) or bad client: the
                // session is dead. Other errors keep the old session.
                String err = r.optString("error", "");
                if ("invalid_grant".equals(err) || "invalid_client".equals(err)) {
                    clearOAuthSession();
                    authExpired = true;
                    StartupLog.log("Dang nhap: phien het han — can dang nhap lai");
                } else {
                    StartupLog.log("Dang nhap: refresh token LOI (" + err + ")");
                }
                return false;
            }
            // Google may rotate the refresh token; keep the old one when
            // it does not return a new one.
            String newRefresh = r.optString("refresh_token", "");
            if (newRefresh.isEmpty()) newRefresh = refresh;
            long expiresIn = r.optLong("expires_in", 3600);
            long expiry = System.currentTimeMillis() + Math.max(60, expiresIn) * 1000;
            storeOAuthTokens(access, newRefresh, expiry, o.email());
            session = new OAuthSession(access, newRefresh, expiry, o.email());
            StartupLog.log("Dang nhap: refresh token OK");
            return true;
        } catch (Exception e) {
            return false; // network error — keep the old session, retry later
        }
    }

    /** v1.0.43: drop the OAuth session (in-memory + stored blob) without
     * touching the client credentials or the cookie blob. */
    private void clearOAuthSession() {
        if (session instanceof OAuthSession) session = null;
        try {
            if (appCtx != null) appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_OAUTH_BLOB).apply();
        } catch (Exception ignored) { }
    }

    /** v1.0.43: POST a form to a Google endpoint and parse the JSON
     * reply. Returns the parsed object even on HTTP errors (Google
     * returns {"error": ...}); null only on network/parse failure.
     * Never logs the body (it carries tokens). */
    private JSONObject postForm(String urlStr, String body) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(urlStr);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b); os.flush(); os.close();
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return new JSONObject(sb.toString());
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** v1.0.43: the "email" claim from the id_token payload (JWT — the
     * signature is NOT verified here; the token came from Google's
     * token endpoint over HTTPS and the email is display-only). */
    private String emailFromIdToken(String idToken) {
        try {
            if (idToken == null || idToken.isEmpty()) return "";
            String[] parts = idToken.split("\\.");
            if (parts.length < 2) return "";
            byte[] raw = Base64.decode(parts[1], Base64.URL_SAFE);
            JSONObject payload = new JSONObject(new String(raw, "UTF-8"));
            return payload.optString("email", "");
        } catch (Exception e) { return ""; }
    }

    /** v1.0.43: fallback for the account email when the id_token has
     * none — the OpenID userinfo endpoint with the fresh access token. */
    private String fetchUserinfoEmail(String accessToken) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(OAUTH_USERINFO_URL);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Authorization", "Bearer " + accessToken);
            int code = c.getResponseCode();
            if (code >= 400) return "";
            InputStream in = c.getInputStream();
            if (in == null) return "";
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return new JSONObject(sb.toString()).optString("email", "");
        } catch (Exception e) { return ""; }
        finally {
            if (c != null) try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** v1.0.43: store OAuth tokens encrypted (same Keystore helper as
     * the cookies). Returns false when the blob could NOT be stored. */
    private boolean storeOAuthTokens(String access, String refresh, long expiry, String email) {
        if (appCtx == null) return false;
        if (Build.VERSION.SDK_INT < 23) return false;
        try {
            JSONObject o = new JSONObject();
            o.put("access_token", access);
            o.put("refresh_token", refresh);
            o.put("expiry", expiry);
            o.put("email", email == null ? "" : email);
            String blob = encrypt(o.toString());
            if (blob == null) return false;
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_OAUTH_BLOB, blob).apply();
            return true;
        } catch (Exception e) {
            StartupLog.log("YouTubeAuth luu oauth LOI: " + e);
            return false;
        }
    }

    /** v1.0.43: random CSRF state (32 bytes, base64url, no padding) for
     * the OAuth flow — generated by RemoteServer per /api/auth/url. */
    public static String randomState() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    public boolean isSignedIn() {
        SessionSource s = session;
        return s != null && s.isSignedIn();
    }

    public String accountName() { return accountName == null ? "" : accountName; }
    public void setAccountName(String name) {
        if (name == null) name = "";
        name = name.trim();
        if (name.equals(accountName)) return;
        accountName = name;
        try {
            if (appCtx != null) appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_ACCOUNT, name).apply();
        } catch (Exception ignored) { }
    }

    /** Attach Cookie + SAPISIDHASH + Origin headers to an InnerTube call.
     * No-op when signed out. Never logs cookie values. */
    /** v1.0.50: OkHttp variant of applyAuthHeaders — same Cookie +
     * SAPISIDHASH + Origin headers on a Request.Builder. The old
     * HttpURLConnection overload is gone: YoutubeApi moved to the
     * shared OkHttp client (Ipv4FirstDns) and this was its only
     * caller. */
    public void applyAuthHeaders(okhttp3.Request.Builder b) {
        SessionSource s = session;
        if (s == null || !s.isSignedIn()) return;
        String cookies = s.cookieHeader();
        if (cookies == null || cookies.isEmpty()) return;
        try {
            b.header("Cookie", cookies);
            String hash = sapisidHashHeader(s.sapisid());
            if (hash != null) b.header("Authorization", hash);
            b.header("X-Origin", SAPISID_ORIGIN);
            b.header("X-Goog-AuthUser", "0");
            b.header("X-Youtube-Bootstrap-Logged-In", "true");
        } catch (Exception ignored) { }
    }

    /** "SAPISIDHASH <ts>_<sha1(ts + ' ' + sapisid + ' ' + origin)>"
     * (yt-dlp _generate_sapisidhash_header). Null when no SAPISID. */
    public static String sapisidHashHeader(String sapisid) {
        if (sapisid == null || sapisid.isEmpty()) return null;
        try {
            long ts = System.currentTimeMillis() / 1000;
            String input = ts + " " + sapisid + " " + SAPISID_ORIGIN;
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(input.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) hex.append(String.format("%02x", b & 0xff));
            return "SAPISIDHASH " + ts + "_" + hex.toString();
        } catch (Exception e) { return null; }
    }

    /** Parse a CookieManager header ("a=b; c=d") into name->value.
     * Values are kept in memory only; never logged. */
    private static Map<String, String> parseCookies(String header) {
        Map<String, String> m = new HashMap<>();
        if (header == null) return m;
        for (String part : header.split(";")) {
            String p = part.trim();
            int i = p.indexOf('=');
            if (i > 0) m.put(p.substring(0, i).trim(), p.substring(i + 1).trim());
        }
        return m;
    }

    /** Cookie NAMES only (for logs) — never values. */
    private static String cookieNames(Map<String, String> cookies) {
        List<String> names = new ArrayList<>(cookies.keySet());
        java.util.Collections.sort(names);
        StringBuilder sb = new StringBuilder();
        for (String n : names) { if (sb.length() > 0) sb.append(", "); sb.append(n); }
        return sb.toString();
    }

    /**
     * Capture the session from the TV WebView's CookieManager after the
     * user signed in on Google's own page. Returns true when a signed-in
     * session was stored. Requires LOGIN_INFO (or SID+SAPISID) — a header
     * with only VISITOR_INFO1_LIVE / CONSENT is NOT a sign-in.
     */
    public synchronized boolean saveFromWebViewCookies(String cookieHeader) {
        Map<String, String> cookies = parseCookies(cookieHeader);
        CookieSession cand = new CookieSession(cookieHeader, cookies);
        if (!cand.isSignedIn()) {
            StartupLog.log("Dang nhap YouTube: chua thay LOGIN_INFO (cookie: "
                    + cookieNames(cookies) + ")");
            return false;
        }
        session = cand;
        if (!storeEncrypted(cookieHeader)) {
            // Keystore unavailable (API < 23 or broken keystore): the
            // session still works for this process lifetime, but it will
            // NOT survive a restart. Never store cookies in plaintext.
            StartupLog.log("Dang nhap YouTube OK (chi trong phien nay — "
                    + "khong luu duoc keystore; cookie: " + cookieNames(cookies) + ")");
            return true;
        }
        StartupLog.log("Dang nhap YouTube OK (da luu ma hoa; cookie: "
                + cookieNames(cookies) + ")");
        return true;
    }

    /** Sign out: drop the in-memory session, delete the encrypted blob
     * + account name, and clear the youtube.com cookies from the
     * WebView's CookieManager (main thread — CookieManager requires it).
     * After this the app behaves EXACTLY like v1.0.35 (anonymous ladder).
     * v1.0.43: also revokes the OAuth refresh token at Google (so the
     * grant dies server-side) and deletes the stored OAuth tokens.
     * The OAuth CLIENT credentials are NOT cleared — the user must not
     * have to re-paste them after a sign-out. */
    public synchronized void signOut() {
        final SessionSource old = session;
        final String oldRefresh = (old instanceof OAuthSession)
                ? ((OAuthSession) old).refreshToken() : null;
        session = null;
        accountName = "";
        authExpired = false;
        probePremiumLikely = false;
        probeSummary = "";
        probeVideoId = "";
        try {
            if (appCtx != null) appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_BLOB).remove(KEY_OAUTH_BLOB).remove(KEY_ACCOUNT).apply();
        } catch (Exception ignored) { }
        // v1.0.43: revoke the OAuth grant server-side (best effort, own
        // thread — never blocks the caller). No token value is logged.
        if (oldRefresh != null && !oldRefresh.isEmpty()) {
            final String cid = oauthClientId;
            final String csec = oauthClientSecret;
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        String body = "token=" + URLEncoder.encode(oldRefresh, "UTF-8");
                        postForm(OAUTH_REVOKE_URL, body);
                        StartupLog.log("Dang xuat YouTube: da xoa phien oauth");
                    } catch (Exception ignored) { }
                }
            }, "oauth-revoke").start();
        }
        try {
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override public void run() {
                    try {
                        CookieManager cm = CookieManager.getInstance();
                        cm.removeAllCookies(null);
                        cm.removeSessionCookies(null);
                        cm.flush();
                    } catch (Exception ignored) { }
                }
            });
        } catch (Exception ignored) { }
        StartupLog.log("Dang xuat YouTube: da xoa phien + cookie");
    }

    // ---------- Premium probe (instrument only) ----------

    /** Record the probe outcome for one video (from YoutubeApi). */
    public void setProbe(String videoId, boolean likely, String summary) {
        probeVideoId = videoId == null ? "" : videoId;
        probePremiumLikely = likely;
        probeSummary = summary == null ? "" : summary;
    }
    public boolean probePremiumLikely() { return probePremiumLikely; }
    public String probeSummary() { return probeSummary; }
    public String probeVideoId() { return probeVideoId; }

    // ---------- manual "Tôi có Premium" toggle (persisted) ----------

    public boolean isPremiumManual() {
        try {
            if (appCtx == null) return false;
            return appCtx.getSharedPreferences("karaoke_prefs", Context.MODE_PRIVATE)
                    .getBoolean("premium_manual", false);
        } catch (Exception e) { return false; }
    }
    public void setPremiumManual(boolean on) {
        try {
            if (appCtx != null) appCtx.getSharedPreferences("karaoke_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("premium_manual", on).apply();
        } catch (Exception ignored) { }
        StartupLog.log("Premium (tay): " + (on ? "BAT — anh bao co Premium" : "TAT"));
    }

    /** Effective Premium indicator: manual toggle wins, else the probe. */
    public boolean isPremiumLikely() {
        return isPremiumManual() || probePremiumLikely;
    }
    /** "manual" | "probe" | "none" — where the indicator came from. */
    public String premiumSource() {
        if (isPremiumManual()) return "manual";
        if (probePremiumLikely) return "probe";
        return "none";
    }

    // ---------- encrypted storage (AndroidKeyStore AES/GCM) ----------

    private synchronized void loadStored() {
        loaded = true;
        if (appCtx == null) return;
        try {
            SharedPreferences p = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            accountName = p.getString(KEY_ACCOUNT, "");
            // v1.0.43: the user's own OAuth client (encrypted, runtime
            // only — never in source). Loaded first so finishOAuth and
            // refreshes can use it.
            String clientBlob = p.getString(KEY_OAUTH_CLIENT, null);
            if (clientBlob != null && !clientBlob.isEmpty()) {
                String plain = decrypt(clientBlob);
                if (plain != null && !plain.isEmpty()) {
                    try {
                        JSONObject o = new JSONObject(plain);
                        oauthClientId = o.optString("client_id", "");
                        oauthClientSecret = o.optString("client_secret", "");
                    } catch (Exception ignored) { }
                }
            }
            // v1.0.43: OAuth session first — it wins over the cookie
            // session when its tokens exist (a refresh token survives
            // expiry; an access token alone must still be valid).
            String oauthBlob = p.getString(KEY_OAUTH_BLOB, null);
            if (oauthBlob != null && !oauthBlob.isEmpty()) {
                String plain = decrypt(oauthBlob);
                if (plain != null && !plain.isEmpty()) {
                    try {
                        JSONObject o = new JSONObject(plain);
                        OAuthSession cand = new OAuthSession(
                                o.optString("access_token", ""),
                                o.optString("refresh_token", ""),
                                o.optLong("expiry", 0),
                                o.optString("email", ""));
                        if (cand.isSignedIn()) {
                            session = cand;
                            if (!cand.email().isEmpty()) accountName = cand.email();
                            StartupLog.log("YouTubeAuth: khoi phuc phien oauth (" + cand.email() + ")");
                            return; // OAuth active — the cookie blob stays stored, unused
                        }
                    } catch (Exception ignored) { }
                }
                StartupLog.log("YouTubeAuth: phien oauth da luu het han — can dang nhap lai");
                authExpired = true;
            }
            String blob = p.getString(KEY_BLOB, null);
            if (blob == null || blob.isEmpty()) return;
            String cookies = decrypt(blob);
            if (cookies == null || cookies.isEmpty()) {
                StartupLog.log("YouTubeAuth: khong giai ma duoc phien da luu — can dang nhap lai");
                return;
            }
            Map<String, String> m = parseCookies(cookies);
            CookieSession cand = new CookieSession(cookies, m);
            if (cand.isSignedIn()) {
                session = cand;
                StartupLog.log("YouTubeAuth: khoi phuc phien da luu (cookie: " + cookieNames(m) + ")");
            } else {
                StartupLog.log("YouTubeAuth: phien da luu het han — can dang nhap lai");
            }
        } catch (Exception e) {
            StartupLog.log("YouTubeAuth load LOI: " + e);
        }
    }

    /** Returns false when the blob could NOT be stored encrypted
     * (caller keeps the session in memory only). */
    private boolean storeEncrypted(String cookies) {
        if (appCtx == null) return false;
        if (Build.VERSION.SDK_INT < 23) {
            StartupLog.log("YouTubeAuth: API < 23 — khong co Keystore, chi giu phien trong RAM");
            return false;
        }
        try {
            String blob = encrypt(cookies);
            if (blob == null) return false;
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_BLOB, blob).apply();
            return true;
        } catch (Exception e) {
            StartupLog.log("YouTubeAuth luu LOI: " + e);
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

    /** Base64( IV(12) || ciphertext+tag ). */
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
            StartupLog.log("YouTubeAuth ma hoa LOI: " + e);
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
}
