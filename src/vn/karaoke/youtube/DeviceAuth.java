package vn.karaoke.youtube;

import org.json.JSONObject;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * v1.0.61: OAuth 2.0 Device Authorization Grant (RFC 8628) — pure
 * protocol helpers, NO Android dependency (harness-testable).
 *
 * Used ONLY with the user's OWN Google Cloud "TV and Limited Input
 * devices" client (public client ID baked into the APK in
 * YouTubeAuth.DEVICE_CLIENT_ID). The device/code step goes DIRECT to
 * Google (client_id + scope only — it needs no secret). The token
 * exchange and the refresh do NOT go to Google from the app: Google
 * REQUIRES the client_secret at the token endpoint for this client
 * type (proven live 2026-11-29: HTTP 400 "Missing required
 * parameter: client_secret" without it), so the exchange and the
 * refresh go through the user's OWN Cloudflare Worker
 * (WORKER_EXCHANGE_URL / WORKER_REFRESH_URL) as JSON
 * {"device_code": ...} / {"refresh_token": ...}. The Worker adds
 * client_id + client_secret + grant_type server-side and passes
 * Google's token JSON back unchanged — the app NEVER contains,
 * sends, logs or stores any secret. NEVER call these helpers with
 * any other app's client (YouTube TV's / SmartTube's device flow
 * stays banned), NEVER use youtube.com/activate, NEVER use Lounge
 * / "Link with TV code" — google.com/device ONLY.
 *
 * Endpoints: POST https://oauth2.googleapis.com/device/code
 * (client_id + scope) -> device_code, user_code, verification_url,
 * verification_url_complete, expires_in, interval. Then poll POST
 * WORKER_EXCHANGE_URL (JSON {"device_code": ...}) until the user
 * approves on google.com/device. The device_code itself is NEVER
 * returned to the panel — only user_code + verification_url are
 * shown. Refreshes of a device grant POST WORKER_REFRESH_URL with
 * JSON {"refresh_token": ...}.
 */
public final class DeviceAuth {
    private DeviceAuth() { }

    public static final String DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code";
    // v1.0.61: the token exchange + refresh go through the user's OWN
    // Cloudflare Worker (karaoke-auth), which holds the client secret
    // as an encrypted Worker secret and adds it server-side. The app
    // NEVER talks to Google's token endpoint for a device grant and
    // NEVER contains a secret.
    public static final String WORKER_BASE = "https://karaoke-auth.tracthong2001.workers.dev";
    public static final String WORKER_EXCHANGE_URL = WORKER_BASE + "/exchange";
    public static final String WORKER_REFRESH_URL = WORKER_BASE + "/refresh";

    /** Body for POST device/code: client_id + scope only. */
    public static String codeRequestBody(String clientId, String scope) {
        return "client_id=" + enc(clientId) + "&scope=" + enc(scope);
    }

    /** Parsed device/code success response, or null when the reply is
     * not a usable code grant (error / missing fields). */
    public static final class CodeGrant {
        public final String deviceCode, userCode, verificationUrl, verificationUrlComplete;
        public final long expiresIn, interval;
        CodeGrant(String dc, String uc, String vu, String vuc, long exp, long iv) {
            deviceCode = dc; userCode = uc; verificationUrl = vu;
            verificationUrlComplete = vuc; expiresIn = exp; interval = iv;
        }
    }

    public static CodeGrant parseCodeResponse(JSONObject r) {
        if (r == null) return null;
        String dc = r.optString("device_code", "");
        String uc = r.optString("user_code", "");
        String vu = r.optString("verification_url", "");
        if (dc.isEmpty() || uc.isEmpty() || vu.isEmpty()) return null;
        return new CodeGrant(dc, uc, vu, r.optString("verification_url_complete", ""),
                Math.max(60, r.optLong("expires_in", 1800)),
                Math.max(5, r.optLong("interval", 5)));
    }

    /** Body for POST WORKER_EXCHANGE_URL (token poll): JSON
     * {"device_code": ...} only — the Worker adds client_id +
     * client_secret + grant_type server-side. NO secret in the app,
     * ever. Built with JSONObject so the code is escaped correctly. */
    public static String exchangeRequestBody(String deviceCode) {
        try {
            return new JSONObject().put("device_code", deviceCode == null ? "" : deviceCode).toString();
        } catch (Exception e) {
            return "{\"device_code\":\"\"}";
        }
    }

    /** Body for POST WORKER_REFRESH_URL for a DEVICE session: JSON
     * {"refresh_token": ...} only — the Worker adds client_id +
     * client_secret + grant_type server-side. NO secret in the app. */
    public static String refreshRequestBody(String refreshToken) {
        try {
            return new JSONObject().put("refresh_token", refreshToken == null ? "" : refreshToken).toString();
        } catch (Exception e) {
            return "{\"refresh_token\":\"\"}";
        }
    }

    /** Map a token-endpoint reply to a poll status. "authorized" only
     * when an access_token is present. "pending" covers both
     * authorization_pending and a transient network failure (null
     * reply) — the caller keeps polling. "slow_down" is kept distinct
     * so the caller can lengthen the interval before re-polling. */
    public static String pollStatus(JSONObject r) {
        if (r == null) return "pending";
        if (!r.optString("access_token", "").isEmpty()) return "authorized";
        String err = r.optString("error", "");
        if ("authorization_pending".equals(err)) return "pending";
        if ("slow_down".equals(err)) return "slow_down";
        if ("access_denied".equals(err)) return "denied";
        if ("expired_token".equals(err)) return "expired";
        return "error";
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (UnsupportedEncodingException e) { return ""; }
    }
}
