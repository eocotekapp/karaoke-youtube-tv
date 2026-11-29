package vn.karaoke.youtube;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * YouTube InnerTube client (custom, NOT SmartTube/NewPipe/ReVanced).
 * Primary: youtubei/v1/search + /player, client ANDROID.
 * Resolve: VISIONOS HLS first (v1.0.31, the original Gathin mechanism),
 * then Invidious HLS, then progressive itag 18 last.
 * v1.0.36: when the user is signed in (own session cookies — see
 * YouTubeAuth), a signed-in WEB player attempt runs FIRST (TVHTML5
 * second); its usable candidates go in front of the ladder below,
 * and a failure there changes nothing. v1.0.43: the signed-in session
 * may also be OAuth with the user's OWN Google Cloud client
 * (YouTubeAuth "oauth" source) — then the same WEB/TVHTML5 calls
 * carry "Authorization: Bearer" instead of cookies, same order, same
 * fallback to the anonymous ladder.
 * Fallbacks: oEmbed + Invidious-compatible instances.
 * Clean rewrite from the behaviour spec.
 */
public class YoutubeApi {
    public static final String UA = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip";
    public static final String CLIENT_VERSION = "21.26.364";
    /** v1.0.31: VISIONOS client (the ORIGINAL Gathin mechanism, decoded
     * from tvhome-new.apk classes3.dex YoutubeApi.innertubePlayer /
     * playerBody / postJson). Safari UA + numeric client id 101.
     * QUIRK (kept verbatim — verified live WITH it): osName/osVersion
     * are "Android"/"11" even for VISIONOS (the original sets
     * visionOS/26.5.23O471 first, then unconditionally overwrites
     * with Android/11). */
    public static final String VISIONOS_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
    private static final String VISIONOS_CLIENT_VERSION = "1.02";
    /** v1.0.36: signed-in InnerTube (own session cookies — see
     * YouTubeAuth). WEB first (yt-dlp's cookie default), TVHTML5 second.
     * WEB version 2.20260708.00.00 is the one yt-dlp pinned at
     * 2026-09-16 (c7fb478d — corroborated by glimpse F3InnerTube.md and
     * invio-core's client table, both read 2026-11-28); TVHTML5
     * 7.20260114.12.00 / downgraded 5.20260114 per MeeTube §6. The WEB
     * attempt uses the Safari UA (same string as VISIONOS_UA): with a
     * Safari UA the WEB client returns a pre-merged hlsManifestUrl
     * (MeeTube §4) — directly playable, no deciphering. Stale versions
     * can soft-block; the v1.0.35 ladder below is the fallback, so a
     * stale version can never fail a song. */
    private static final String WEB_CLIENT_VERSION = "2.20260708.00.00";
    private static final String TVHTML5_CLIENT_VERSION = "7.20260114.12.00";
    private static final String[] INVIDIOUS = {
        "https://invidious.ducks.party",
        "https://invidious.materialio.us",
        "https://yt.chocolatemoo53.com"
    };
    private static final long DIRECT_TTL_MS = 10 * 60 * 1000;
    private static final long URL_TTL_MS = 60 * 60 * 1000;

    private static class CacheEntry { String json; long until; CacheEntry(String j, long u) { json = j; until = u; } }
    private final java.util.Map<String, CacheEntry> directCache = new java.util.HashMap<>();
    private final java.util.Map<String, CacheEntry> urlCache = new java.util.HashMap<>();
    public volatile String visitorData = "";
    private volatile long deadUntil = 0;

    /** v1.0.49: per-source attempt log for the last resolve() on this
     * instance — read by /api/resolve/test (diagnostic only). Each
     * entry: {source, ok, code, detail?} — source is one of
     * signed-in-web / signed-in-tvhtml5 / signed-in-android /
     * visionos / android / invidious; code is the HTTP code when
     * known ("" otherwise). Cleared at the start of resolve(). */
    /** v1.0.52: HARD deadline for one resolve() — 25 s from the
     * first call. WHY: on 2026-11-29 a dead WARP tunnel made
     * /api/resolve/test hang 45 s+ with no reply: each ladder step
     * has its own 15 s connect / 30 s read timeout, so the
     * AGGREGATE was unbounded (signed-in web + tvhtml5 + android +
     * visionos x2 + invidious, one after another). Every fetch
     * below checks the deadline before starting AND caps its OkHttp
     * call at the remaining budget (see newResolveCall), so a
     * resolve can never run past ~25 s however dead the network
     * is. 0 = no resolve in flight (search / oEmbed on the shared
     * instance are unaffected). Set + cleared by the resolve()
     * wrapper in a finally, so a reused instance can never carry
     * a stale deadline into a later call. */
    private static final long RESOLVE_DEADLINE_MS = 25000;
    private volatile long resolveDeadlineMs = 0;

    private void checkResolveDeadline() throws Exception {
        long d = resolveDeadlineMs;
        if (d > 0 && System.currentTimeMillis() > d) throw new Exception("resolve timeout 25s");
    }

    /** v1.0.52: build an OkHttp call capped at the remaining
     * resolve budget (when a deadline is set) — a fetch that
     * starts just before the deadline must not run a full 15 s
     * connect + 30 s read past it. No deadline (0) means the
     * client's own timeouts apply, unchanged. Media fetches
     * (ExoPlayer data source, /stream proxy) never go through
     * here, so a long segment download is never cut short by
     * this. */
    private okhttp3.Call newResolveCall(okhttp3.Request req) {
        okhttp3.Call call = HttpClients.youtube().newCall(req);
        long d = resolveDeadlineMs;
        if (d > 0) {
            long left = d - System.currentTimeMillis();
            if (left <= 0) left = 1;
            call.timeout().deadline(left, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        return call;
    }

    private final JSONArray resolveAttempts = new JSONArray();
    public JSONArray getResolveAttempts() {
        JSONArray out = new JSONArray();
        synchronized (resolveAttempts) {
            for (int i = 0; i < resolveAttempts.length(); i++) out.put(resolveAttempts.optJSONObject(i));
        }
        return out;
    }
    private void recordAttempt(String source, boolean ok, String code, String detail) {
        try {
            JSONObject o = new JSONObject();
            o.put("source", source);
            o.put("ok", ok);
            o.put("code", code == null ? "" : code);
            if (detail != null && !detail.isEmpty()) o.put("detail", detail);
            synchronized (resolveAttempts) { resolveAttempts.put(o); }
        } catch (Exception ignored) { }
    }
    /** "HTTP 403" / "HTTP 403: ..." -> "403", "" when unknown. */
    private static String httpCodeOf(Exception e) {
        if (e == null) return "";
        String m = e.getMessage();
        if (m == null) return "";
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("HTTP (\\d{3})").matcher(m);
        return mm.find() ? mm.group(1) : "";
    }

    /** v1.0.50: the address family of the ip= embedded in a YouTube
     * manifest/segment URL — "v4" (dotted quads), "v6" (contains ':')
     * or "none" (no ip= param). Segment URLs are bound to that IP,
     * so the family tells whether the mint and the fetch used the
     * same stack. */
    public static String manifestIpFamily(String url) {
        if (url == null) return "none";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/ip/([^/]+)/").matcher(url);
        if (!m.find()) return "none";
        String ip = m.group(1);
        try { ip = java.net.URLDecoder.decode(ip, "UTF-8"); } catch (Exception ignored) { }
        return ip.contains(":") ? "v6" : "v4";
    }

    private static String manifestHost(String url) {
        if (url == null) return "";
        try { return new java.net.URL(url).getHost(); } catch (Exception ignored) { return ""; }
    }

    /** Family of the ip= in the FIRST box-minted HLS manifest of this
     * resolve ("v4"/"v6"/"none"). First wins; reset at the start of
     * resolve(). Read by /api/resolve/test. Invidious manifests are
     * NOT counted — their ip= is the Invidious server's, not the
     * box's. */
    private volatile String lastManifestIpFamily = "none";

    public String getLastManifestIpFamily() {
        return lastManifestIpFamily == null ? "none" : lastManifestIpFamily;
    }

    private void noteHlsManifest(String url) {
        if (url == null || url.isEmpty()) return;
        if (!"none".equals(lastManifestIpFamily)) return;
        lastManifestIpFamily = manifestIpFamily(url);
    }

    public static class Video {
        public String id, title, channel, thumb;
        public long durationMs;
        public String durationText;
        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("id", id); o.put("title", title == null ? "" : title);
                o.put("channel", channel == null ? "" : channel);
                // v1.0.29: the real Gathin panel reads artist + duration
                // (seconds) from search results, like it does from queue items.
                o.put("artist", channel == null ? "" : channel);
                o.put("thumb", thumb == null ? ("https://i.ytimg.com/vi/" + id + "/hqdefault.jpg") : thumb);
                o.put("durationMs", durationMs);
                o.put("duration", durationMs / 1000);
                o.put("durationText", durationText == null ? "" : durationText);
                o.put("kind", "video"); // v1.0.53: mixed search results
                return o;
            } catch (Exception e) { return new JSONObject(); }
        }
    }

    /** v1.0.36: a subscribed channel (panel "Kênh đăng ký").
     * v1.0.53: subs/videoCount/handle come from search channel
     * renderers — raw InnerTube text, never invented ("" when the
     * response does not carry it). */
    public static class Channel {
        public String id, title, thumb;
        public String subs = "", videoCount = "", handle = "";
        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("id", id); o.put("title", title == null ? "" : title);
                o.put("thumb", thumb == null ? "" : thumb);
                o.put("kind", "channel"); // v1.0.53: mixed search results
                o.put("subs", subs == null ? "" : subs);
                o.put("videoCount", videoCount == null ? "" : videoCount);
                o.put("handle", handle == null ? "" : handle);
                return o;
            } catch (Exception e) { return new JSONObject(); }
        }
    }

    /** v1.0.50: same call over the shared OkHttp client (Ipv4FirstDns)
     * — same URL, headers, timeouts and "HTTP <code>[: body]" errors
     * as the old HttpURLConnection version, so every caller (and
     * httpCodeOf) behaves identically. */
    private String fetchText(String urlStr, String postJson) throws Exception {
        checkResolveDeadline(); // v1.0.52
        okhttp3.Request.Builder rb = new okhttp3.Request.Builder().url(urlStr)
                .header("User-Agent", UA)
                .header("Accept", "application/json")
                .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.8");
        if (postJson != null) {
            rb.post(okhttp3.RequestBody.create(postJson.getBytes("UTF-8"),
                    okhttp3.MediaType.parse("application/json")));
            rb.header("X-Goog-Api-Format-Version", "2");
        }
        try (okhttp3.Response resp = newResolveCall(rb.build()).execute()) {
            String body = resp.body() == null ? "" : resp.body().string();
            if (resp.code() >= 400) throw new Exception("HTTP " + resp.code() + ": " + body);
            return body;
        }
    }

    private JSONObject innertube(String path, JSONObject body) throws Exception {
        if (System.currentTimeMillis() < deadUntil) throw new Exception("innertube cooling down");
        try {
            String s = fetchText("https://www.youtube.com/youtubei/v1/" + path + "?prettyPrint=false", body.toString());
            JSONObject o = new JSONObject(s);
            if (o.has("responseContext")) {
                JSONObject vc = o.optJSONObject("responseContext");
                if (vc != null) visitorData = vc.optString("visitorData", visitorData);
            }
            return o;
        } catch (Exception e) {
            deadUntil = System.currentTimeMillis() + 60 * 1000;
            throw e;
        }
    }

    /** v1.0.31: POST to youtubei/v1/player as the VISIONOS client.
     * Headers replicate the original Gathin call verbatim (decoded
     * from tvhome-new.apk): Safari UA, X-YouTube-Client-Name "101",
     * X-YouTube-Client-Version "1.02", X-Goog-Visitor-Id when a
     * visitorData is supplied. NOTE: no X-Goog-Api-Format-Version
     * here — the original does not send it on this path, and the
     * live verification (2026-11-28) used exactly these headers. */
    private String fetchVisionos(String postJson, String visitor) throws Exception {
        checkResolveDeadline(); // v1.0.52
        okhttp3.Request.Builder rb = new okhttp3.Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", VISIONOS_UA)
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", "101")
                .header("X-YouTube-Client-Version", VISIONOS_CLIENT_VERSION);
        if (visitor != null && !visitor.isEmpty()) rb.header("X-Goog-Visitor-Id", visitor);
        rb.post(okhttp3.RequestBody.create(postJson.getBytes("UTF-8"),
                okhttp3.MediaType.parse("application/json")));
        try (okhttp3.Response resp = newResolveCall(rb.build()).execute()) {
            String body = resp.body() == null ? "" : resp.body().string();
            if (resp.code() >= 400) throw new Exception("HTTP " + resp.code() + ": " + body);
            return body;
        }
    }

    /** v1.0.31: the VISIONOS player body, verbatim from the original
     * (playerBody in the Gathin dex). visitorData is included in the
     * client object only when non-null. The osName/osVersion quirk
     * ("Android"/"11" for a VISIONOS client) is intentional — see the
     * VISIONOS_UA comment above. */
    private static JSONObject visionosBody(String videoId, String visitor) throws Exception {
        JSONObject client = new JSONObject();
        client.put("clientName", "VISIONOS");
        client.put("clientVersion", VISIONOS_CLIENT_VERSION);
        client.put("hl", "en");
        client.put("gl", "US");
        client.put("clientScreen", "WATCH");
        client.put("deviceMake", "Apple");
        client.put("deviceModel", "RealityDevice17,1");
        client.put("osName", "Android");
        client.put("osVersion", "11");
        client.put("androidSdkVersion", 30);
        client.put("userAgent", VISIONOS_UA);
        if (visitor != null && !visitor.isEmpty()) client.put("visitorData", visitor);
        JSONObject ctx = new JSONObject();
        ctx.put("client", client);
        JSONObject body = new JSONObject();
        body.put("context", ctx);
        body.put("videoId", videoId);
        body.put("contentCheckOk", true);
        body.put("racyCheckOk", true);
        return body;
    }

    /** Refresh the cached visitorData from a player response (the
     * original keeps it in a YoutubeApi field and reuses it). */
    private void updateVisitorData(JSONObject r) {
        if (r == null) return;
        JSONObject vc = r.optJSONObject("responseContext");
        if (vc != null) {
            String vd = vc.optString("visitorData", "");
            if (!vd.isEmpty()) visitorData = vd;
        }
    }

    /** v1.0.37: drop the cached visitor session + resolve caches.
     * A visitorData can go stale/flagged after hours of use —
     * YouTube then answers that session with stream-less responses
     * (ANDROID 200 + zero formats, VISIONOS LOGIN_REQUIRED with the
     * same visitorData) and the app stays stuck until a process
     * restart. Clearing forces a fresh session on the next call.
     * Used by the VISIONOS stale-session retry (via the field
     * directly), the 403 re-resolve in MesuPlayer, and the manual
     * "Lấy link mới" fix button. The urlCache is unused today (only
     * directCache is read/written) but is cleared too so no stale
     * entry can survive a session reset. */
    public void clearSession() { clearSession(null); }
    public void clearSession(String videoId) {
        visitorData = "";
        if (videoId == null || videoId.isEmpty()) {
            directCache.clear();
            urlCache.clear();
        } else {
            directCache.remove(videoId);
            urlCache.remove(videoId);
        }
    }

    /** Does this player response carry a usable HLS manifest URL? */
    private static boolean hasHlsManifest(JSONObject r) {
        if (r == null) return false;
        JSONObject sd = r.optJSONObject("streamingData");
        if (sd == null) return false;
        String hls = sd.optString("hlsManifestUrl", null);
        return hls != null && !hls.isEmpty();
    }

    /** v1.0.31: the original Gathin two-call visitorData dance
     * (innertubePlayer(videoId, VISIONOS=true) in the Gathin dex).
     * Call 1 sends the cached visitorData when the instance has one
     * (later resolves reuse it). If call 1 already returns a usable
     * HLS manifest, use it — no forced call 2. Otherwise, if call 1
     * yielded a FRESH visitorData (different from what call 1 sent),
     * call 2 sends it (body + X-Goog-Visitor-Id header). Verified
     * live 2026-11-28: call 1 without visitorData -> LOGIN_REQUIRED
     * but responseContext carries visitorData; call 2 with it -> OK +
     * hlsManifestUrl (manifest.googlevideo.com) + ALL adaptiveFormats
     * with direct URLs (jkVlEvuGjg8 23/23, 4s7OVBc6HBo 30/30). If
     * call 1 was sent WITH visitorData and still came back
     * LOGIN_REQUIRED with the same visitorData, a call 2 would be
     * identical — return the call-1 response and let the caller fall
     * through to Invidious. Throws on HTTP errors; the caller
     * (resolveVisionosHls) converts that to null.
     * v1.0.37: EXCEPTION to the above — a call 1 sent WITH a
     * visitorData that comes back LOGIN_REQUIRED with the SAME
     * visitorData and no manifest means the cached session is
     * stale/flagged (proven live 2026-11-28 ~20:11: after ~2 h of
     * use every track resolved to "[hls (invidious)]" only and every
     * HLS load 403'd, while the same videos resolved fine from the
     * VM). YouTube keeps answering that session with stream-less
     * responses, so the app stays stuck until the process restarts.
     * In that case clear the cached visitorData and retry ONCE from
     * scratch (call 1 with no visitorData, then call 2 with the
     * fresh data if offered). */
    private JSONObject innertubePlayerVisionOS(String videoId) throws Exception {
        String sentVd = visitorData; // what call 1 will send (may be "")
        JSONObject body = visionosBody(videoId, sentVd.isEmpty() ? null : sentVd);
        JSONObject r = new JSONObject(fetchVisionos(body.toString(), sentVd.isEmpty() ? null : sentVd));
        updateVisitorData(r);
        if (hasHlsManifest(r)) return r;
        // v1.0.50: up to TWO visitorData exchange rounds. Call 1 may
        // answer LOGIN_REQUIRED while offering a FRESH visitorData;
        // each round sends the fresh one and may be offered yet
        // another — stop when a round yields a manifest, when no new
        // data is offered, or after 2 rounds. (The old code did one
        // exchange and returned whatever call 2 said, even a second
        // LOGIN_REQUIRED with newer data.)
        for (int round = 0; round < 2; round++) {
            String freshVd = visitorData;
            if (freshVd.isEmpty() || freshVd.equals(sentVd)) break;
            JSONObject body2 = visionosBody(videoId, freshVd);
            JSONObject r2 = new JSONObject(fetchVisionos(body2.toString(), freshVd));
            updateVisitorData(r2);
            if (hasHlsManifest(r2)) return r2;
            sentVd = freshVd;
            r = r2;
        }
        // v1.0.37: call 1 was sent WITH a visitorData and came back
        // LOGIN_REQUIRED with the SAME one and no manifest — the
        // session is stale/flagged. Clear it and retry once from
        // scratch; a second identical answer costs one more call and
        // the caller still falls through to Invidious, so this can
        // never make a resolve worse.
        if (!sentVd.isEmpty() && visitorData.equals(sentVd)) {
            StartupLog.log("Resolve " + videoId + " visionos: visitorData cu, lay moi");
            visitorData = "";
            JSONObject body3 = visionosBody(videoId, null);
            JSONObject r3 = new JSONObject(fetchVisionos(body3.toString(), null));
            updateVisitorData(r3);
            if (hasHlsManifest(r3)) return r3;
            String freshVd2 = visitorData;
            if (!freshVd2.isEmpty()) {
                JSONObject body4 = visionosBody(videoId, freshVd2);
                JSONObject r4 = new JSONObject(fetchVisionos(body4.toString(), freshVd2));
                updateVisitorData(r4);
                return r4;
            }
            return r3;
        }
        return r;
    }

    /** v1.0.38: the VISIONOS player response itself (not just the HLS
     * URL) — the quiet resolve needs videoDetails (title/author/
     * lengthSeconds) from it so no ANDROID call is needed for
     * metadata. Returns the response when it carries a usable HLS
     * manifest, null otherwise. Never throws. */
    public JSONObject resolveVisionosPlayer(String videoId) {
        try {
            JSONObject r = innertubePlayerVisionOS(videoId);
            if (hasHlsManifest(r)) {
                String hls = r.optJSONObject("streamingData").optString("hlsManifestUrl");
                noteHlsManifest(hls);
                StartupLog.log("Resolve " + videoId + " visionos: co hlsManifestUrl ip="
                        + lastManifestIpFamily + " host=" + manifestHost(hls));
                recordAttempt("visionos", true, "200", null);
                return r;
            }
            recordAttempt("visionos", false, "", "no-manifest");
        } catch (Exception e) {
            StartupLog.log("Resolve " + videoId + " visionos LOI: " + e);
            recordAttempt("visionos", false, httpCodeOf(e), null);
        }
        return null;
    }

    /** v1.0.31: VISIONOS HLS manifest URL for a video, or null.
     * Never throws — any failure (HTTP error, no manifest, no
     * visitorData) just means the caller falls through to Invidious. */
    public String resolveVisionosHls(String videoId) {
        JSONObject r = resolveVisionosPlayer(videoId);
        if (r == null) return null;
        return r.optJSONObject("streamingData").optString("hlsManifestUrl");
    }

    // ================= v1.0.36: signed-in InnerTube (own cookies) =================

    /** POST to youtubei/v1/<endpoint> as a signed-in WEB/TVHTML5 client.
     * v1.0.36 (cookie session): Cookie + SAPISIDHASH + Origin from
     * YouTubeAuth (the user's own session). v1.0.43 (OAuth session):
     * "Authorization: Bearer" (after ensureFreshToken()) instead —
     * Bearer is used ONLY here, on WEB/TVHTML5, never on ANDROID.
     * On HTTP 401 with an OAuth session the token is refreshed once
     * and the call retried once. Throws "HTTP <code>" on HTTP errors —
     * the caller logs it and falls through to the next client / the
     * anonymous ladder. */
    private String fetchSignedIn(String endpoint, JSONObject body, String clientName, String clientVersion) throws Exception {
        Exception lastErr = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            checkResolveDeadline(); // v1.0.52 (each attempt — a 401-refresh retry must not run past the deadline either)
            YouTubeAuth auth = YouTubeAuth.getInstance();
            boolean oauth = "oauth".equals(auth.sessionSourceName());
            okhttp3.Request.Builder rb = new okhttp3.Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/" + endpoint + "?prettyPrint=false")
                    .header("User-Agent", VISIONOS_UA) // Safari UA: WEB returns pre-merged HLS with it (MeeTube §4)
                    .header("Content-Type", "application/json")
                    .header("X-YouTube-Client-Name", clientName)
                    .header("X-YouTube-Client-Version", clientVersion)
                    .header("Origin", "https://www.youtube.com");
            if (!visitorData.isEmpty()) rb.header("X-Goog-Visitor-Id", visitorData);
            if (oauth) {
                String bearer = auth.bearerToken();
                if (bearer != null && !bearer.isEmpty())
                    rb.header("Authorization", "Bearer " + bearer);
            } else {
                auth.applyAuthHeaders(rb);
            }
            rb.post(okhttp3.RequestBody.create(body.toString().getBytes("UTF-8"),
                    okhttp3.MediaType.parse("application/json")));
            try (okhttp3.Response resp = newResolveCall(rb.build()).execute()) { // v1.0.52: capped at the resolve deadline
                int code = resp.code();
                String sb = resp.body() == null ? "" : resp.body().string();
                if (code == 401 && oauth && attempt == 0) {
                    // Stale/revoked token between the freshness check and
                    // this call — refresh once and retry once.
                    if (auth.refreshOAuthToken()) continue;
                }
                if (code >= 400) throw new Exception("HTTP " + code);
                return sb;
            }
        }
        throw lastErr != null ? lastErr : new Exception("HTTP 401");
    }

    private static JSONObject signedInPlayerBody(String videoId, String clientName, String clientVersion, String visitor) throws Exception {
        JSONObject client = new JSONObject();
        client.put("clientName", clientName);
        client.put("clientVersion", clientVersion);
        client.put("hl", "vi");
        client.put("gl", "VN");
        client.put("userAgent", VISIONOS_UA);
        if (visitor != null && !visitor.isEmpty()) client.put("visitorData", visitor);
        JSONObject ctx = new JSONObject();
        ctx.put("client", client);
        JSONObject body = new JSONObject();
        body.put("context", ctx);
        body.put("videoId", videoId);
        body.put("contentCheckOk", true);
        body.put("racyCheckOk", true);
        body.put("playbackContext", new JSONObject().put("contentPlaybackContext",
                new JSONObject().put("html5Preference", "HTML5_PREF_WANTS")));
        return body;
    }

    /** What a signed-in player response carries. Adaptive plain-url
     * formats are counted for the probe but NOT offered as candidates:
     * a video-only adaptive stream is useless alone (no audio) — only
     * a progressive mux or an HLS manifest plays. */
    private static class SignedInResult {
        JSONArray candidates = new JSONArray();
        boolean sabrOnly = false;
        boolean hasAds = false;
        boolean hasHls = false;
        int plainFormats = 0;
        String playability = "";
        /** v1.0.49: playabilityStatus.reason (e.g. why a signed-in
         * call returned no streams) — logged on failure. */
        String playabilityReason = "";
    }

    private static SignedInResult analyzeSignedInPlayer(JSONObject r) {
        SignedInResult out = new SignedInResult();
        if (r == null) return out;
        JSONObject ps = r.optJSONObject("playabilityStatus");
        if (ps != null) {
            out.playability = ps.optString("status", "");
            out.playabilityReason = ps.optString("reason", "");
        }
        // Ads: any of these present means the account is being served ads
        // (Premium accounts get none). Instrument only — never gates.
        out.hasAds = r.has("playerAds") || r.has("adPlacements") || r.has("adSlots");
        JSONObject sd = r.optJSONObject("streamingData");
        if (sd == null) return out;
        String hls = sd.optString("hlsManifestUrl", null);
        if (hls != null && !hls.isEmpty()) {
            out.hasHls = true;
            try {
                JSONObject c = new JSONObject();
                c.put("url", hls); c.put("kind", "hls");
                out.candidates.put(c);
            } catch (Exception ignored) { }
        }
        boolean hasSabr = sd.has("serverAbrStreamingUrl");
        JSONArray af = sd.optJSONArray("adaptiveFormats");
        if (af != null) {
            for (int i = 0; i < af.length(); i++) {
                JSONObject f = af.optJSONObject(i);
                if (f == null || !f.has("url")) continue; // ciphered — unusable, no deciphering
                out.plainFormats++;
            }
        }
        JSONArray fmts = sd.optJSONArray("formats");
        if (fmts != null) {
            for (int i = 0; i < fmts.length(); i++) {
                JSONObject f = fmts.optJSONObject(i);
                if (f == null || !f.has("url")) continue;
                try {
                    JSONObject c = new JSONObject();
                    c.put("url", f.optString("url"));
                    c.put("kind", "progressive");
                    c.put("itag", f.optInt("itag"));
                    out.candidates.put(c);
                } catch (Exception ignored) { }
            }
        }
        out.sabrOnly = hasSabr && !out.hasHls && out.candidates.length() == 0;
        return out;
    }

    /**
     * v1.0.36: signed-in player attempt (WEB first, TVHTML5 second).
     * Returns usable candidates (hlsManifestUrl or plain-url progressive)
     * tagged "signed-in-web"/"signed-in-tv", or null when the signed-in
     * path yields nothing usable (HTTP error / LOGIN_REQUIRED / SABR-only
     * / DRM / no streams). NEVER throws — any failure just means the
     * caller falls through to the v1.0.35 ladder unchanged. Also records
     * the Premium probe (one log line per video, instrument only).
     * v1.0.49: ANDROID fallback — when WEB and TVHTML5 BOTH fail with
     * HTTP 403 (the box-side pattern after ~2 h of use: the Bearer
     * token is still valid, but those two clients are refused), try
     * ANDROID (client id 3) with the same Bearer token. OAuth sessions
     * ONLY: Bearer is NEVER sent on ANDROID otherwise (the old rule —
     * the anonymous ANDROID ladder below stays unauthenticated, and a
     * cookie session never attempts ANDROID here).
     */
    public JSONArray resolveSignedIn(String videoId) {
        YouTubeAuth auth = YouTubeAuth.getInstance();
        if (!auth.isSignedIn()) return null;
        String[][] clients = {{"WEB", "1", WEB_CLIENT_VERSION}, {"TVHTML5", "7", TVHTML5_CLIENT_VERSION}};
        boolean web403 = false, tv403 = false;
        for (String[] cl : clients) {
            SignedInAttempt a = trySignedInClient(videoId, cl[0], cl[1], cl[2]);
            if (a.candidates != null && a.candidates.length() > 0) return a.candidates;
            if ("WEB".equals(cl[0])) web403 = a.http403;
            else tv403 = a.http403;
        }
        if (web403 && tv403 && "oauth".equals(auth.sessionSourceName())) {
            SignedInAttempt a = trySignedInClient(videoId, "ANDROID", "3", CLIENT_VERSION);
            if (a.candidates != null && a.candidates.length() > 0) return a.candidates;
        }
        return null;
    }

    /** v1.0.49: one signed-in player attempt for one client (the old
     * resolveSignedIn loop body, extracted so WEB / TVHTML5 / ANDROID
     * share it). Returns the usable candidates (null when none) and
     * whether the attempt failed with HTTP 403. */
    private static class SignedInAttempt {
        JSONArray candidates = null;
        boolean http403 = false;
    }

    private SignedInAttempt trySignedInClient(String videoId, String name, String num, String ver) {
        SignedInAttempt out = new SignedInAttempt();
        String src = "signed-in-" + name.toLowerCase();
        try {
            JSONObject body = signedInPlayerBody(videoId, name, ver, visitorData.isEmpty() ? null : visitorData);
            String s = fetchSignedIn("player", body, num, ver);
            JSONObject r = new JSONObject(s);
            updateVisitorData(r);
            SignedInResult res = analyzeSignedInPlayer(r);
            // Premium probe: signed in + no ads + usable streams =>
            // "co the la Premium". There is no official Premium flag;
            // absence of adPlacements/playerAds is the observable
            // signal (research §2). Never gates playback.
            boolean likely = !res.hasAds && (res.hasHls || res.candidates.length() > 0);
            String probe = "Premium probe: " + videoId + " signed-in " + name.toLowerCase()
                    + " ads=" + (res.hasAds ? "co" : "khong")
                    + " hls=" + (res.hasHls ? "co" : "khong")
                    + " sabr-only=" + (res.sabrOnly ? "co" : "khong")
                    + " plainFormats=" + res.plainFormats
                    + " playability=" + res.playability
                    + " => premium " + (likely ? "CO THE" : "chua thay dau hieu");
            StartupLog.log(probe);
            YouTubeAuth.getInstance().setProbe(videoId, likely, probe);
            if (res.candidates.length() > 0) {
                for (int i = 0; i < res.candidates.length(); i++) {
                    JSONObject c = res.candidates.optJSONObject(i);
                    if (c != null) {
                        c.put("source", src);
                        // v1.0.50: first box-minted HLS manifest of
                        // this resolve (analyzeSignedInPlayer is
                        // static, so the note lives here).
                        if ("hls".equals(c.optString("kind"))) noteHlsManifest(c.optString("url"));
                    }
                }
                StartupLog.log("Phat " + videoId + ": signed-in " + name.toLowerCase()
                        + " OK (" + res.candidates.length() + " ung vien)");
                recordAttempt(src, true, "200", null);
                out.candidates = res.candidates;
                return out;
            }
            String detail = "no-stream sabr-only=" + res.sabrOnly
                    + " playability=" + res.playability
                    + (res.playabilityReason.isEmpty() ? "" : " reason=" + res.playabilityReason);
            StartupLog.log("Phat " + videoId + ": signed-in " + name.toLowerCase()
                    + " khong co stream dung duoc (sabr-only=" + res.sabrOnly
                    + ", playability=" + res.playability
                    + (res.playabilityReason.isEmpty() ? "" : ", reason=" + res.playabilityReason) + ")");
            recordAttempt(src, false, "", detail);
        } catch (Exception e) {
            // HTTP 400/401/403 (stale client version, bad/expired
            // session, SABR/DRM enforcement) — logged, then the next
            // client, then the anonymous ladder. Never fails the song.
            String m = e.getMessage();
            if (m != null && m.length() > 200) m = m.substring(0, 200);
            StartupLog.log("Phat " + videoId + ": signed-in " + name.toLowerCase() + " LOI: " + m);
            String code = httpCodeOf(e);
            out.http403 = "403".equals(code);
            recordAttempt(src, false, code, null);
        }
        return out;
    }

    /** Collect every JSONObject stored under `key` anywhere in the tree
     * (browse responses nest videoRenderer/channelRenderer at varying
     * depths: sectionListRenderer / itemSectionRenderer / gridRenderer /
     * shelfRenderer...). A matched object is NOT recursed into, so a
     * nested renderer of the same kind is never double-counted. */
    private static void collectRenderers(Object node, String key, JSONArray out) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (k.equals(key) && v instanceof JSONObject) out.put(v);
                else collectRenderers(v, key, out);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collectRenderers(a.opt(i), key, out);
        }
    }

    private static Video videoFromRenderer(JSONObject vr) {
        if (vr == null) return null;
        Video v = new Video();
        v.id = vr.optString("videoId");
        if (v.id == null || v.id.isEmpty()) return null;
        v.title = runsText(vr.optJSONObject("title"));
        v.channel = runsText(vr.optJSONObject("longBylineText"));
        if (v.channel.isEmpty()) v.channel = runsText(vr.optJSONObject("ownerText"));
        v.durationText = runsText(vr.optJSONObject("lengthText"));
        v.durationMs = parseDuration(v.durationText);
        v.thumb = bestThumb(vr.optJSONObject("thumbnail"));
        return v;
    }

    /** v1.0.36: signed-in browse (WEB client + own cookies). Throws when
     * signed out or on HTTP errors — the caller answers ok:false. */
    public JSONObject browseSignedIn(String browseId, String params) throws Exception {
        if (!YouTubeAuth.getInstance().isSignedIn()) throw new Exception("chua dang nhap YouTube");
        JSONObject client = new JSONObject();
        client.put("clientName", "WEB");
        client.put("clientVersion", WEB_CLIENT_VERSION);
        client.put("hl", "vi");
        client.put("gl", "VN");
        client.put("userAgent", VISIONOS_UA);
        if (!visitorData.isEmpty()) client.put("visitorData", visitorData);
        JSONObject ctx = new JSONObject();
        ctx.put("client", client);
        JSONObject body = new JSONObject();
        body.put("context", ctx);
        body.put("browseId", browseId);
        if (params != null && !params.isEmpty()) body.put("params", params);
        JSONObject r = new JSONObject(fetchSignedIn("browse", body, "1", WEB_CLIENT_VERSION));
        updateVisitorData(r);
        return r;
    }

    /** v1.0.36: the user's subscribed channels (FEsubscriptions). */
    public List<Channel> browseSubscriptions() throws Exception {
        JSONObject r = browseSignedIn("FEsubscriptions", null);
        JSONArray found = new JSONArray();
        collectRenderers(r, "channelRenderer", found);
        List<Channel> out = new ArrayList<>();
        for (int i = 0; i < found.length(); i++) {
            JSONObject cr = found.optJSONObject(i);
            if (cr == null) continue;
            Channel ch = new Channel();
            ch.id = cr.optString("channelId");
            ch.title = runsText(cr.optJSONObject("title"));
            ch.thumb = bestThumb(cr.optJSONObject("thumbnail"));
            if (ch.id != null && !ch.id.isEmpty()) out.add(ch);
        }
        StartupLog.log("Kenh dang ky: " + out.size() + " kenh");
        return out;
    }

    /** v1.0.36: videos of one subscribed channel (videos tab). */
    public List<Video> browseChannelVideos(String channelId) throws Exception {
        JSONObject r = browseSignedIn(channelId, "EgZ2aWRlb3M%3D");
        JSONArray found = new JSONArray();
        collectRenderers(r, "videoRenderer", found);
        List<Video> out = new ArrayList<>();
        for (int i = 0; i < found.length(); i++) {
            Video v = videoFromRenderer(found.optJSONObject(i));
            if (v != null) out.add(v);
        }
        StartupLog.log("Video cua kenh " + channelId + ": " + out.size() + " video");
        return out;
    }

    /** v1.0.36: the user's watch history (FEhistory). */
    public List<Video> browseHistory() throws Exception {
        JSONObject r = browseSignedIn("FEhistory", null);
        JSONArray found = new JSONArray();
        collectRenderers(r, "videoRenderer", found);
        List<Video> out = new ArrayList<>();
        for (int i = 0; i < found.length(); i++) {
            Video v = videoFromRenderer(found.optJSONObject(i));
            if (v != null) out.add(v);
        }
        StartupLog.log("Lich su xem: " + out.size() + " video");
        return out;
    }

    /** Prepend list A in front of list B (new JSONArray). */
    private static JSONArray prepend(JSONArray a, JSONArray b) {
        JSONArray out = new JSONArray();
        if (a != null) for (int i = 0; i < a.length(); i++) out.put(a.optJSONObject(i));
        if (b != null) for (int i = 0; i < b.length(); i++) out.put(b.optJSONObject(i));
        return out;
    }

    private JSONObject clientContext() throws Exception {
        JSONObject client = new JSONObject();
        client.put("clientName", "ANDROID");
        client.put("clientVersion", CLIENT_VERSION);
        client.put("androidSdkVersion", 30);
        client.put("userAgent", UA);
        client.put("hl", "vi");
        client.put("gl", "VN");
        if (!visitorData.isEmpty()) client.put("visitorData", visitorData);
        JSONObject ctx = new JSONObject();
        ctx.put("client", client);
        JSONObject body = new JSONObject();
        body.put("context", ctx);
        return body;
    }

    private static String runsText(JSONObject o) {
        if (o == null) return "";
        if (o.has("simpleText")) return o.optString("simpleText");
        JSONArray runs = o.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) sb.append(runs.optJSONObject(i).optString("text"));
        return sb.toString();
    }

    private static long parseDuration(String t) {
        if (t == null || t.isEmpty()) return 0;
        String[] p = t.split(":");
        long s = 0;
        try {
            for (String x : p) s = s * 60 + Long.parseLong(x.trim());
        } catch (Exception ignored) { }
        return s * 1000;
    }

    private static String bestThumb(JSONObject th) {
        if (th == null) return null;
        JSONArray arr = th.optJSONArray("thumbnails");
        if (arr == null || arr.length() == 0) return null;
        JSONObject last = arr.optJSONObject(arr.length() - 1);
        return last == null ? null : last.optString("url");
    }

    /** v1.0.53: one page of search results (mixed video + channel)
     * with the InnerTube continuation token for the next page
     * ("" = no more pages). Tokens are self-contained: a page request
     * needs only the token, never the query/type again. */
    public static class SearchPage {
        public List<JSONObject> items = new ArrayList<>();
        public String continuation = "";
        /** v1.0.60: Shorts dropped by the search filter while
         * building this page (diagnostic — logged by searchPage,
         * not sent to the panel). */
        public int shortsDropped = 0;
    }

    /** v1.0.53: one page of a channel's videos (+ the channel header). */
    public static class ChannelPage {
        public Channel channel;
        public List<Video> videos = new ArrayList<>();
        public String continuation = "";
    }

    /** v1.0.53: InnerTube search-type filter params (verified live
     * 2026-11-29 from the VM: channel filter returns 20
     * compactChannelModel elements, video filter 19 compactVideo
     * renderers). Sent verbatim in the JSON body, %3D form included. */
    private static final String SEARCH_PARAMS_VIDEO = "EgIQAQ%3D%3D";
    private static final String SEARCH_PARAMS_CHANNEL = "EgIQAg%3D%3D";

    /** v1.0.53: the sectionListRenderer of a search response — live
     * InnerTube (ANDROID, 2026-11-29) nests it DIRECTLY under
     * contents; the shape this parser was written against
     * (twoColumnSearchResultsRenderer.primaryContents) is kept as
     * a fallback. Either shape yields the same sections. */
    private static JSONObject sectionListRenderer(JSONObject r) {
        if (r == null) return null;
        JSONObject contents = r.optJSONObject("contents");
        if (contents == null) return null;
        JSONObject sl = contents.optJSONObject("sectionListRenderer");
        if (sl != null) return sl;
        JSONObject tc = contents.optJSONObject("twoColumnSearchResultsRenderer");
        if (tc == null) return null;
        JSONObject pc = tc.optJSONObject("primaryContents");
        if (pc == null) return null;
        return pc.optJSONObject("sectionListRenderer");
    }

    /** v1.0.53: the next-page token of a sectionListRenderer /
     * sectionListContinuation / appendContinuationItemsAction —
     * continuations[0].nextContinuationData.continuation, else a
     * trailing continuationItemRenderer's token. "" = no more. */
    private static String nextContinuation(JSONObject o) {
        if (o == null) return "";
        JSONArray cs = o.optJSONArray("continuations");
        if (cs != null) for (int i = 0; i < cs.length(); i++) {
            JSONObject item = cs.optJSONObject(i);
            if (item == null) continue;
            JSONObject nc = item.optJSONObject("nextContinuationData");
            if (nc != null) {
                String t = nc.optString("continuation");
                if (t != null && !t.isEmpty()) return t;
            }
        }
        JSONArray found = new JSONArray();
        collectRenderers(o, "continuationItemRenderer", found);
        for (int i = 0; i < found.length(); i++) {
            JSONObject ci = found.optJSONObject(i);
            if (ci == null) continue;
            JSONObject ep = ci.optJSONObject("continuationEndpoint");
            if (ep == null) continue;
            JSONObject cc = ep.optJSONObject("continuationCommand");
            if (cc == null) continue;
            String t = cc.optString("token");
            if (t != null && !t.isEmpty()) return t;
        }
        return "";
    }

    /** v1.0.53: last thumbnail "sources" URL (avatar / lockup
     * images use "sources", not "thumbnails"). */
    private static String bestSource(JSONObject img) {
        if (img == null) return null;
        JSONArray arr = img.optJSONArray("sources");
        if (arr == null || arr.length() == 0) return null;
        JSONObject last = arr.optJSONObject(arr.length() - 1);
        return last == null ? null : last.optString("url");
    }

    /** v1.0.53: channel from a classic channelRenderer /
     * compactChannelRenderer. subs/videoCount are raw InnerTube
     * text ("" when absent — never invented). */
    private static Channel channelFromRenderer(JSONObject cr) {
        if (cr == null) return null;
        Channel ch = new Channel();
        ch.id = cr.optString("channelId");
        if (ch.id == null || ch.id.isEmpty()) return null;
        ch.title = runsText(cr.optJSONObject("title"));
        ch.thumb = bestThumb(cr.optJSONObject("thumbnail"));
        ch.subs = runsText(cr.optJSONObject("subscriberCountText"));
        ch.videoCount = runsText(cr.optJSONObject("videoCountText"));
        return ch;
    }

    /** v1.0.53: channel from the new element format — live shape
     * (2026-11-29): elementRenderer.newElement.type.componentType
     * .model.compactChannelModel.compactChannelData { attributedTitle
     * .content, onTap.innertubeCommand.browseEndpoint.browseId,
     * subscriberCount ("962 N người đăng ký"), videoCount,
     * handle, avatar.image.sources[] }. */
    private static Channel channelFromElement(JSONObject el) {
        if (el == null) return null;
        JSONObject m = el.optJSONObject("newElement");
        if (m != null) m = m.optJSONObject("type");
        if (m != null) m = m.optJSONObject("componentType");
        if (m != null) m = m.optJSONObject("model");
        if (m != null) m = m.optJSONObject("compactChannelModel");
        if (m == null) return null;
        JSONObject d = m.optJSONObject("compactChannelData");
        if (d == null) return null;
        Channel ch = new Channel();
        JSONObject onTap = d.optJSONObject("onTap");
        if (onTap != null) {
            JSONObject cmd = onTap.optJSONObject("innertubeCommand");
            if (cmd != null) {
                JSONObject be = cmd.optJSONObject("browseEndpoint");
                if (be != null) ch.id = be.optString("browseId");
            }
        }
        if (ch.id == null || ch.id.isEmpty()) return null;
        JSONObject at = d.optJSONObject("attributedTitle");
        ch.title = at != null ? at.optString("content") : "";
        if (ch.title == null || ch.title.isEmpty()) ch.title = d.optString("title");
        if (ch.title == null || ch.title.isEmpty()) ch.title = d.optString("handle");
        ch.subs = d.optString("subscriberCount");
        ch.videoCount = d.optString("videoCount");
        ch.handle = d.optString("handle");
        JSONObject av = d.optJSONObject("avatar");
        if (av != null) ch.thumb = bestSource(av.optJSONObject("image"));
        return ch;
    }

    /** v1.0.60: max duration of a YouTube Short (3:00 — Shorts
     * can be up to 3 minutes since Oct 2024). The ANDROID search
     * response carries NO Shorts marker at all (verified live
     * 2026-11-29 from the VM on ~1000 items over 4 responses:
     * no reelItemRenderer / reelShelfRenderer / reelWatchEndpoint /
     * /shorts/ URL / Shorts badge — Shorts arrive as plain
     * compactVideoRenderer with a watchEndpoint), so duration is
     * the only in-band signal. Proven on the same responses:
     * 18/18 sampled videos <= 3:00 are true Shorts (final URL
     * /shorts/<id> after following redirects), 0/5 over 10 min
     * are. Trade-off: a genuine non-Short video <= 3:00 is also
     * dropped. */
    private static final long SHORTS_MAX_DURATION_MS = 180_000;

    /** v1.0.60: true when a video/compactVideo renderer is a
     * YouTube Short. Checks, in order: (b) reelWatchEndpoint,
     * (c) any "/shorts/" URL inside navigationEndpoint,
     * (d) a Shorts badge / SHORTS time-status overlay,
     * (e) duration <= 3:00 (the only signal the ANDROID client
     * actually returns — see SHORTS_MAX_DURATION_MS). Live /
     * upcoming videos have no lengthText (duration 0) and are
     * never dropped. */
    private static boolean isShortsVideo(JSONObject vr) {
        if (vr == null) return false;
        JSONObject ne = vr.optJSONObject("navigationEndpoint");
        if (ne != null) {
            if (ne.has("reelWatchEndpoint")) return true;
            if (containsShortsUrl(ne)) return true;
        }
        JSONArray badges = vr.optJSONArray("badges");
        if (badges != null) for (int i = 0; i < badges.length(); i++) {
            JSONObject b = badges.optJSONObject(i);
            if (b == null) continue;
            JSONObject mb = b.optJSONObject("metadataBadgeRenderer");
            if (mb != null && "Shorts".equalsIgnoreCase(runsText(mb.optJSONObject("label")))) return true;
        }
        JSONArray ovs = vr.optJSONArray("thumbnailOverlays");
        if (ovs != null) for (int i = 0; i < ovs.length(); i++) {
            JSONObject ov = ovs.optJSONObject(i);
            if (ov == null) continue;
            JSONObject ts = ov.optJSONObject("thumbnailOverlayTimeStatusRenderer");
            if (ts != null && "SHORTS".equalsIgnoreCase(ts.optString("style"))) return true;
        }
        long ms = parseDuration(runsText(vr.optJSONObject("lengthText")));
        return ms > 0 && ms <= SHORTS_MAX_DURATION_MS;
    }

    /** v1.0.60: recursive "/shorts/" scan of one JSON subtree
     * (navigationEndpoint only — never titles/thumbnails). */
    private static boolean containsShortsUrl(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONArray names = o.names();
            if (names != null) for (int i = 0; i < names.length(); i++) {
                if (containsShortsUrl(o.opt(names.optString(i)))) return true;
            }
            return false;
        }
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) if (containsShortsUrl(a.opt(i))) return true;
            return false;
        }
        return node instanceof String && ((String) node).contains("/shorts/");
    }

    /** v1.0.53: one search item (video or channel) -> its JSON.
     * videoRenderer and compactVideoRenderer share the same fields
     * (live ANDROID search returns compactVideoRenderer). Unknown
     * item kinds (radio shelves, chips, ads) are skipped.
     * v1.0.60: returns the number of Shorts dropped. Shorts are
     * filtered ONLY here (search path) — channel pages use their
     * own parser and are untouched. */
    private static int parseSearchItems(JSONArray items, List<JSONObject> out) {
        if (items == null || out == null) return 0;
        int dropped = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            if (it.has("reelItemRenderer")) { dropped++; continue; }
            JSONObject vr = it.optJSONObject("videoRenderer");
            if (vr == null) vr = it.optJSONObject("compactVideoRenderer");
            if (vr != null) {
                if (isShortsVideo(vr)) { dropped++; continue; }
                Video v = videoFromRenderer(vr);
                if (v != null) out.add(v.toJson());
                continue;
            }
            JSONObject cr = it.optJSONObject("channelRenderer");
            if (cr == null) cr = it.optJSONObject("compactChannelRenderer");
            if (cr != null) {
                Channel ch = channelFromRenderer(cr);
                if (ch != null) out.add(ch.toJson());
                continue;
            }
            JSONObject el = it.optJSONObject("elementRenderer");
            if (el != null) {
                Channel ch = channelFromElement(el);
                if (ch != null) out.add(ch.toJson());
            }
        }
        return dropped;
    }

    /** v1.0.53: parse the sections of a first-page search response
     * in order — itemSectionRenderer AND shelfRenderer (vertical /
     * horizontal lists) both carry result items. */
    private void parseSearchFirstPage(JSONObject r, SearchPage page) {
        JSONObject sl = sectionListRenderer(r);
        if (sl == null) return;
        JSONArray sections = sl.optJSONArray("contents");
        if (sections != null) for (int i = 0; i < sections.length(); i++) {
            JSONObject sec = sections.optJSONObject(i);
            if (sec == null) continue;
            JSONObject isr = sec.optJSONObject("itemSectionRenderer");
            if (isr != null) { page.shortsDropped += parseSearchItems(isr.optJSONArray("contents"), page.items); continue; }
            JSONObject shelf = sec.optJSONObject("shelfRenderer");
            if (shelf != null) {
                JSONObject content = shelf.optJSONObject("content");
                if (content == null) continue;
                JSONObject vl = content.optJSONObject("verticalListRenderer");
                if (vl != null) { page.shortsDropped += parseSearchItems(vl.optJSONArray("items"), page.items); continue; }
                JSONObject hl = content.optJSONObject("horizontalListRenderer");
                if (hl != null) page.shortsDropped += parseSearchItems(hl.optJSONArray("items"), page.items);
            }
        }
        page.continuation = nextContinuation(sl);
    }

    /** v1.0.53: parse a search continuation response — live shape:
     * continuationContents.sectionListContinuation (same sections
     * as page 1); fallback onResponseReceivedCommands/Actions
     * appendContinuationItemsAction.continuationItems. */
    private void parseSearchContinuation(JSONObject r, SearchPage page) {
        JSONObject cc = r.optJSONObject("continuationContents");
        if (cc != null) {
            JSONObject slc = cc.optJSONObject("sectionListContinuation");
            if (slc != null) {
                JSONArray sections = slc.optJSONArray("contents");
                if (sections != null) for (int i = 0; i < sections.length(); i++) {
                    JSONObject sec = sections.optJSONObject(i);
                    if (sec == null) continue;
                    JSONObject isr = sec.optJSONObject("itemSectionRenderer");
                    if (isr != null) page.shortsDropped += parseSearchItems(isr.optJSONArray("contents"), page.items);
                }
                page.continuation = nextContinuation(slc);
                return;
            }
        }
        JSONArray acts = r.optJSONArray("onResponseReceivedCommands");
        if (acts == null) acts = r.optJSONArray("onResponseReceivedActions");
        if (acts != null) for (int i = 0; i < acts.length(); i++) {
            JSONObject act = acts.optJSONObject(i);
            if (act == null) continue;
            JSONObject ac = act.optJSONObject("appendContinuationItemsAction");
            if (ac == null) continue;
            page.shortsDropped += parseSearchItems(ac.optJSONArray("continuationItems"), page.items);
            String c = nextContinuation(ac);
            if (!c.isEmpty()) page.continuation = c;
        }
    }

    /** v1.0.53: search videos AND channels, one page at a time.
     * type: "all" | "video" | "channel". continuation: "" for page 1,
     * else the token the previous page returned (it already encodes
     * query+type). Invidious fallback covers page 1 only, videos
     * only, no continuation. */
    public SearchPage searchPage(String query, String type, String continuation) throws Exception {
        SearchPage page = new SearchPage();
        if (continuation != null && !continuation.isEmpty()) {
            JSONObject body = clientContext();
            body.put("continuation", continuation);
            JSONObject r = innertube("search", body);
            parseSearchContinuation(r, page);
            topUpSearchPage(page); // v1.0.60
            return page;
        }
        String t = type == null ? "all" : type;
        boolean innerTubeOk = false;
        try {
            JSONObject body = clientContext();
            body.put("query", query);
            if ("video".equals(t)) body.put("params", SEARCH_PARAMS_VIDEO);
            else if ("channel".equals(t)) body.put("params", SEARCH_PARAMS_CHANNEL);
            JSONObject r = innertube("search", body);
            parseSearchFirstPage(r, page);
            innerTubeOk = true;
        } catch (Exception e) {
            StartupLog.log("Tim '" + query + "' InnerTube LOI: " + e + " -> thu Invidious");
            // fall through to Invidious
        }
        if (innerTubeOk) {
            topUpSearchPage(page); // v1.0.60
            if (!page.items.isEmpty()) {
                StartupLog.log("Tim '" + query + "' [" + t + "] -> " + page.items.size() + " ket qua (InnerTube, da loc " + page.shortsDropped + " shorts)"
                        + (page.continuation.isEmpty() ? "" : " + tiep"));
                return page;
            }
            // InnerTube worked but everything was filtered out (or
            // empty): fall through to Invidious as before.
        }
        List<Video> inv = searchInvidious(query);
        for (Video v : inv) page.items.add(v.toJson());
        page.shortsDropped += invidiousShortsDropped;
        page.continuation = "";
        return page;
    }

    /** v1.0.60: top up a filtered search page server-side — when
     * fewer than 10 video items remain and a continuation token
     * exists, fetch the next page (max 2 extra fetches per
     * searchPage call) and merge, keeping the final token. The
     * panel's 'N kết quả' count then reflects the filtered list
     * without an extra round trip. A failed top-up fetch keeps
     * what the page already has. */
    private void topUpSearchPage(SearchPage page) {
        int extra = 0;
        while (extra < 2) {
            int videos = 0;
            for (JSONObject o : page.items) if ("video".equals(o.optString("kind"))) videos++;
            if (videos >= 10) return;
            if (page.continuation == null || page.continuation.isEmpty()) return;
            try {
                SearchPage next = new SearchPage();
                JSONObject body = clientContext();
                body.put("continuation", page.continuation);
                JSONObject r = innertube("search", body);
                parseSearchContinuation(r, next);
                page.shortsDropped += next.shortsDropped;
                page.items.addAll(next.items);
                page.continuation = next.continuation;
                extra++;
            } catch (Exception e) {
                return;
            }
        }
    }

    /** Search videos (compat wrapper — RemoteServer /api/search now
     * uses searchPage). Returns list of Video. Falls back to
     * Invidious on InnerTube failure. */
    public List<Video> search(String query) throws Exception {
        SearchPage p = searchPage(query, "all", null);
        List<Video> out = new ArrayList<>();
        for (JSONObject o : p.items) {
            if (!"video".equals(o.optString("kind"))) continue;
            Video v = new Video();
            v.id = o.optString("id");
            v.title = o.optString("title");
            v.channel = o.optString("channel");
            v.thumb = o.optString("thumb");
            v.durationMs = o.optLong("durationMs");
            v.durationText = o.optString("durationText");
            if (v.id != null && !v.id.isEmpty()) out.add(v);
        }
        if (out.isEmpty()) throw new Exception("search failed on all sources");
        return out;
    }

    /** v1.0.53: anonymous WEB client context (Safari UA, same as
     * the signed-in WEB calls) — used for channel browse, which
     * works without any sign-in. */
    private JSONObject webContext() throws Exception {
        JSONObject client = new JSONObject();
        client.put("clientName", "WEB");
        client.put("clientVersion", WEB_CLIENT_VERSION);
        client.put("hl", "vi");
        client.put("gl", "VN");
        client.put("userAgent", VISIONOS_UA);
        if (!visitorData.isEmpty()) client.put("visitorData", visitorData);
        JSONObject ctx = new JSONObject();
        ctx.put("client", client);
        JSONObject body = new JSONObject();
        body.put("context", ctx);
        return body;
    }

    private JSONObject webBrowseBody(String channelId, String params) throws Exception {
        JSONObject body = webContext();
        body.put("browseId", channelId);
        if (params != null && !params.isEmpty()) body.put("params", params);
        return body;
    }

    /** v1.0.53: POST to youtubei/v1/<path> as the anonymous WEB
     * client (fetchText is ANDROID-UA only). Same error shape
     * ("HTTP <code>") as innertube(). */
    private JSONObject innertubeWeb(String path, JSONObject body) throws Exception {
        if (System.currentTimeMillis() < deadUntil) throw new Exception("innertube cooling down");
        try {
            okhttp3.Request.Builder rb = new okhttp3.Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/" + path + "?prettyPrint=false")
                    .header("User-Agent", VISIONOS_UA)
                    .header("Accept", "application/json")
                    .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.8")
                    .header("Content-Type", "application/json")
                    .header("X-Goog-Api-Format-Version", "2");
            rb.post(okhttp3.RequestBody.create(body.toString().getBytes("UTF-8"),
                    okhttp3.MediaType.parse("application/json")));
            try (okhttp3.Response resp = newResolveCall(rb.build()).execute()) {
                String s = resp.body() == null ? "" : resp.body().string();
                if (resp.code() >= 400) throw new Exception("HTTP " + resp.code() + ": " + s);
                JSONObject o = new JSONObject(s);
                if (o.has("responseContext")) {
                    JSONObject vc = o.optJSONObject("responseContext");
                    if (vc != null) visitorData = vc.optString("visitorData", visitorData);
                }
                return o;
            }
        } catch (Exception e) {
            deadUntil = System.currentTimeMillis() + 60 * 1000;
            throw e;
        }
    }

    /** v1.0.53: video from a lockupViewModel (channel videos tab,
     * live shape 2026-11-29): contentId = videoId, metadata
     * .lockupMetadataViewModel.title.content, duration = the
     * thumbnail badge whose inlinePlaybackBadgeData marks it as a
     * timestamp ("3:25"; upcoming videos carry "Sắp diễn ra"
     * instead and get no duration), thumb = last image source. */
    private static Video videoFromLockup(JSONObject lv) {
        if (lv == null) return null;
        Video v = new Video();
        v.id = lv.optString("contentId");
        if (v.id == null || v.id.isEmpty()) return null;
        JSONObject meta = lv.optJSONObject("metadata");
        if (meta != null) meta = meta.optJSONObject("lockupMetadataViewModel");
        if (meta != null) v.title = meta.optJSONObject("title").optString("content");
        JSONObject img = lv.optJSONObject("contentImage");
        if (img != null) img = img.optJSONObject("thumbnailViewModel");
        if (img != null) {
            v.thumb = bestSource(img.optJSONObject("image"));
            JSONArray overlays = img.optJSONArray("overlays");
            if (overlays != null) for (int i = 0; i < overlays.length(); i++) {
                JSONObject b = overlays.optJSONObject(i).optJSONObject("thumbnailBottomOverlayViewModel");
                if (b == null) continue;
                JSONArray badges = b.optJSONArray("badges");
                if (badges == null) continue;
                for (int j = 0; j < badges.length(); j++) {
                    JSONObject badge = badges.optJSONObject(j).optJSONObject("thumbnailBadgeViewModel");
                    if (badge == null) continue;
                    if (badge.optJSONObject("inlinePlaybackBadgeData") != null) {
                        v.durationText = badge.optString("text");
                        v.durationMs = parseDuration(v.durationText);
                    }
                }
            }
        }
        return v;
    }

    /** v1.0.53: the "Video" tab's own endpoint params from a
     * channel root browse — they differ per channel (live:
     * "EgZ2aWRlb3PyBgQKAjoA" for DatKaa). The old constant
     * "EgZ2aWRlb3M%3D" returns the home page, not videos.
     * Matched by title "Video", else by the EgZ2aWRlb3M prefix. */
    private static String videoTabParams(JSONObject root) {
        if (root == null) return null;
        JSONObject contents = root.optJSONObject("contents");
        if (contents == null) return null;
        JSONObject tc = contents.optJSONObject("twoColumnBrowseResultsRenderer");
        if (tc == null) return null;
        JSONArray tabs = tc.optJSONArray("tabs");
        if (tabs == null) return null;
        String fallback = null;
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject tab = tabs.optJSONObject(i);
            if (tab == null) continue;
            JSONObject tr = tab.optJSONObject("tabRenderer");
            if (tr == null) continue;
            JSONObject ep = tr.optJSONObject("endpoint");
            if (ep == null) continue;
            JSONObject be = ep.optJSONObject("browseEndpoint");
            if (be == null) continue;
            String p = be.optString("params");
            if (p == null || p.isEmpty()) continue;
            if ("Video".equals(tr.optString("title"))) return p;
            if (fallback == null && p.startsWith("EgZ2aWRlb3M")) fallback = p;
        }
        return fallback;
    }

    /** v1.0.53: channel header from a channel root browse —
     * metadata.channelMetadataRenderer.title + avatar (the
     * c4TabbedHeaderRenderer is empty in anonymous responses).
     * subs stays "" here — the panel already has it from the
     * search row that opened the channel. */
    private static Channel channelFromBrowseRoot(JSONObject root, String channelId) {
        Channel ch = new Channel();
        ch.id = channelId;
        JSONObject md = root.optJSONObject("metadata");
        if (md != null) {
            JSONObject cm = md.optJSONObject("channelMetadataRenderer");
            if (cm != null) {
                ch.title = cm.optString("title");
                ch.thumb = bestThumb(cm.optJSONObject("avatar"));
            }
        }
        JSONObject header = root.optJSONObject("header");
        if (header != null) {
            JSONObject h = header.optJSONObject("c4TabbedHeaderRenderer");
            if (h != null) {
                if (ch.title == null || ch.title.isEmpty()) ch.title = runsText(h.optJSONObject("title"));
                if (ch.thumb == null || ch.thumb.isEmpty()) ch.thumb = bestThumb(h.optJSONObject("avatar"));
                ch.subs = runsText(h.optJSONObject("subscriberCountText"));
            }
        }
        if (ch.title == null) ch.title = "";
        return ch;
    }

    /** v1.0.53: parse a richGridRenderer (videos tab) — lockup
     * items in order, trailing continuationItemRenderer token. */
    private void parseRichGrid(JSONObject rg, ChannelPage page) {
        if (rg == null) return;
        JSONArray items = rg.optJSONArray("contents");
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            JSONObject ri = it.optJSONObject("richItemRenderer");
            if (ri != null) {
                JSONObject content = ri.optJSONObject("content");
                if (content == null) continue;
                JSONObject lv = content.optJSONObject("lockupViewModel");
                if (lv != null) {
                    Video v = videoFromLockup(lv);
                    if (v != null) page.videos.add(v);
                    continue;
                }
                JSONObject vr = content.optJSONObject("videoRenderer");
                if (vr == null) vr = content.optJSONObject("gridVideoRenderer");
                if (vr != null) {
                    Video v = videoFromRenderer(vr);
                    if (v != null) page.videos.add(v);
                }
                continue;
            }
            JSONObject ci = it.optJSONObject("continuationItemRenderer");
            if (ci != null) {
                JSONObject ep = ci.optJSONObject("continuationEndpoint");
                if (ep != null) {
                    JSONObject cc = ep.optJSONObject("continuationCommand");
                    if (cc != null) {
                        String t = cc.optString("token");
                        if (t != null && !t.isEmpty()) page.continuation = t;
                    }
                }
            }
        }
    }

    /** v1.0.53: parse the videos-tab browse response — the
     * selected tab's richGridRenderer (legacy sectionListRenderer
     * with videoRenderer items as fallback). */
    private void parseBrowseVideos(JSONObject r, ChannelPage page) {
        JSONObject contents = r.optJSONObject("contents");
        if (contents == null) return;
        JSONObject tc = contents.optJSONObject("twoColumnBrowseResultsRenderer");
        if (tc == null) return;
        JSONArray tabs = tc.optJSONArray("tabs");
        if (tabs == null) return;
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject tab = tabs.optJSONObject(i);
            if (tab == null) continue;
            JSONObject tr = tab.optJSONObject("tabRenderer");
            if (tr == null) continue;
            JSONObject content = tr.optJSONObject("content");
            if (content == null) continue;
            JSONObject rg = content.optJSONObject("richGridRenderer");
            if (rg != null) { parseRichGrid(rg, page); return; }
            JSONObject sl = content.optJSONObject("sectionListRenderer");
            if (sl != null) {
                JSONArray found = new JSONArray();
                collectRenderers(sl, "videoRenderer", found);
                for (int j = 0; j < found.length(); j++) {
                    Video v = videoFromRenderer(found.optJSONObject(j));
                    if (v != null) page.videos.add(v);
                }
                String c = nextContinuation(sl);
                if (!c.isEmpty()) page.continuation = c;
                return;
            }
        }
    }

    /** v1.0.53: parse a browse continuation response — live shape:
     * onResponseReceivedActions[].appendContinuationItemsAction
     * .continuationItems (rich items + trailing token). */
    private void parseBrowseContinuation(JSONObject r, ChannelPage page) {
        JSONArray acts = r.optJSONArray("onResponseReceivedActions");
        if (acts == null) acts = r.optJSONArray("onResponseReceivedCommands");
        if (acts == null) return;
        for (int i = 0; i < acts.length(); i++) {
            JSONObject act = acts.optJSONObject(i);
            if (act == null) continue;
            JSONObject ac = act.optJSONObject("appendContinuationItemsAction");
            if (ac == null) continue;
            JSONArray items = ac.optJSONArray("continuationItems");
            if (items == null) continue;
            JSONObject fake = new JSONObject();
            try { fake.put("contents", items); } catch (Exception ignored) { }
            parseRichGrid(fake, page);
            String c = nextContinuation(ac);
            if (!c.isEmpty()) page.continuation = c;
        }
    }

    /** v1.0.53: videos of one channel, one page at a time.
     * Anonymous WEB browse, two steps (verified live 2026-11-29):
     * browse the channel root, take the "Video" tab's own params,
     * browse with them -> richGridRenderer + continuation token.
     * continuation: "" for page 1, else the token page 1 returned.
     * Falls back to the signed-in browseChannelVideos() (first page
     * only) when anonymous browse fails. Channel name is stamped
     * onto every video (lockup items carry no channel field). */
    public ChannelPage channelVideosPage(String channelId, String continuation) throws Exception {
        ChannelPage page = new ChannelPage();
        if (continuation != null && !continuation.isEmpty()) {
            JSONObject body = webContext();
            body.put("continuation", continuation);
            JSONObject r = innertubeWeb("browse", body);
            parseBrowseContinuation(r, page);
            return page;
        }
        try {
            JSONObject root = innertubeWeb("browse", webBrowseBody(channelId, null));
            page.channel = channelFromBrowseRoot(root, channelId);
            String tabParams = videoTabParams(root);
            if (tabParams == null || tabParams.isEmpty()) throw new Exception("khong thay tab Video");
            JSONObject r = innertubeWeb("browse", webBrowseBody(channelId, tabParams));
            parseBrowseVideos(r, page);
            if (!page.videos.isEmpty()) {
                for (Video v : page.videos)
                    if (v.channel == null || v.channel.isEmpty()) v.channel = page.channel.title;
                StartupLog.log("Video cua kenh " + channelId + ": " + page.videos.size() + " video (vo danh)"
                        + (page.continuation.isEmpty() ? "" : " + tiep"));
                return page;
            }
            throw new Exception("khong co video");
        } catch (Exception e) {
            StartupLog.log("Video cua kenh " + channelId + " (vo danh) LOI: " + e + " -> thu dang nhap");
        }
        List<Video> signed = browseChannelVideos(channelId);
        page.videos = signed;
        page.continuation = "";
        if (page.channel == null) {
            page.channel = new Channel();
            page.channel.id = channelId;
        }
        for (Video v : page.videos)
            if (v.channel == null || v.channel.isEmpty()) v.channel = page.channel.title;
        return page;
    }

    /** v1.0.60: true when an Invidious search item is a Short —
     * type "short" (when present), a /shorts/ URL, or the same
     * <= 3:00 duration proxy as the InnerTube path. */
    private static boolean isShortsInvidious(JSONObject o) {
        if (o == null) return false;
        if ("short".equalsIgnoreCase(o.optString("type"))) return true;
        String u = o.optString("url");
        if (u != null && u.startsWith("/shorts/")) return true;
        long lenSec = o.optLong("lengthSeconds");
        return lenSec > 0 && lenSec <= 180;
    }

    /** v1.0.60: Shorts dropped by the last searchInvidious call
     * (read by searchPage for the page's shortsDropped total). */
    private int invidiousShortsDropped = 0;

    private List<Video> searchInvidious(String query) throws Exception {
        invidiousShortsDropped = 0;
        for (String host : INVIDIOUS) {
            try {
                String s = fetchText(host + "/api/v1/search?type=video&q=" + URLEncoder.encode(query, "UTF-8"), null);
                JSONArray arr = new JSONArray(s);
                List<Video> out = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    // v1.0.60: drop Shorts (see isShortsInvidious).
                    // Verified live 2026-11-29: type=video returns
                    // only type "video" and no "url" field, so the
                    // duration proxy is the active signal here.
                    if (isShortsInvidious(o)) { invidiousShortsDropped++; continue; }
                    Video v = new Video();
                    v.id = o.optString("videoId");
                    v.title = o.optString("title");
                    v.channel = o.optString("author");
                    v.durationMs = o.optLong("lengthSeconds") * 1000;
                    v.durationText = o.optString("lengthText", "");
                    v.thumb = "https://i.ytimg.com/vi/" + v.id + "/hqdefault.jpg";
                    if (!v.id.isEmpty()) out.add(v);
                }
                if (!out.isEmpty()) {
                    StartupLog.log("Tim '" + query + "' -> " + out.size() + " ket qua (Invidious " + host + ")");
                    return out;
                }
            } catch (Exception ignored) { }
        }
        StartupLog.log("Tim '" + query + "' THAT BAI tren moi nguon");
        LogUploader.send("SEARCH-ERR");
        throw new Exception("search failed on all sources");
    }

    public JSONObject oEmbedItem(String videoId) {
        try {
            String s = fetchText("https://www.youtube.com/oembed?url=" +
                    URLEncoder.encode("https://www.youtube.com/watch?v=" + videoId, "UTF-8") + "&format=json", null);
            return new JSONObject(s);
        } catch (Exception e) { return null; }
    }

    public JSONObject resolve(String videoId) throws Exception {
        return resolve(videoId, false);
    }

    /** v1.0.52: HARD 25 s deadline for one resolve (see
     * RESOLVE_DEADLINE_MS) — set here, cleared in a finally, so
     * the ladder can never hang the caller past ~25 s however dead
     * the network is. */
    public JSONObject resolve(String videoId, boolean fullLadder) throws Exception {
        resolveDeadlineMs = System.currentTimeMillis() + RESOLVE_DEADLINE_MS;
        try {
            return resolveInner(videoId, fullLadder);
        } finally {
            resolveDeadlineMs = 0;
        }
    }

    /**
     * Resolve a videoId to playable candidates.
     * Returns JSONObject: {id, title, durationMs, candidates:[{url, kind, proxied}]}
     * kind: "progressive" (direct mp4) or "hls" (manifest/.m3u8).
     *
     * v1.0.38 QUIET RESOLVE: VISIONOS FIRST. A normal track used to
     * cost ~4 player-API calls (ANDROID + VISIONOS dance x2 +
     * Invidious) even when the first one already had a usable 1080p
     * manifest — and after Google flags the IP/session (user
     * 2026-11-28 21:03: blocked after only 3-4 songs) every extra
     * call is another fingerprint. Now: try VISIONOS first; when it
     * returns a usable HLS manifest, SKIP the ANDROID player call
     * AND the Invidious call for that track entirely — title/duration
     * come from the VISIONOS player response's videoDetails, so no
     * extra call is needed for metadata. A normal track costs ~1
     * player API call instead of ~4. When VISIONOS fails, the ladder
     * below runs unchanged (ANDROID -> Invidious -> progressive,
     * with the v1.0.37 rules: fresh-visitorData retry in the dance,
     * Invidious progressive always appended last). The dance is
     * attempted ONCE per resolve() — the ladder reuses that attempt
     * instead of dancing again (the dance already self-heals via the
     * v1.0.37 fresh-visitorData retry, so a second identical dance
     * adds calls without new information while Google is flagging
     * the IP). fullLadder=true runs the OLD v1.0.37 ladder (ANDROID
     * first, then VISIONOS + Invidious) — used ONLY by the manual
     * "Phát bản 360p" fix, which needs the full candidate list to
     * find itag 18 (the quiet path returns a single VISIONOS HLS
     * candidate and has no progressive entry to force).
     */
    private JSONObject resolveInner(String videoId, boolean fullLadder) throws Exception {
        synchronized (resolveAttempts) {
            while (resolveAttempts.length() > 0) resolveAttempts.remove(0);
        }
        lastManifestIpFamily = "none";
        String cached = getCached(directCache, videoId);
        if (cached != null) return new JSONObject(cached);
        JSONObject result = new JSONObject();
        result.put("id", videoId);
        // v1.0.36: signed-in attempt FIRST (own session cookies — see
        // YouTubeAuth). Its candidates go in FRONT of the anonymous
        // ladder below; a failure here changes nothing — the ladder runs
        // exactly as in v1.0.35, and a signed-in candidate that fails at
        // playback still falls through to visionos/invidious at runtime
        // (v1.0.35 candidate fallback). NEVER fails a song because
        // sign-in exists. Dormant when unsigned (returns null, no network).
        JSONArray signedCands = resolveSignedIn(videoId);
        // v1.0.38: VISIONOS first (quiet path — skipped for fullLadder).
        String quietVisHls = null;
        if (!fullLadder) {
            JSONObject visResp = resolveVisionosPlayer(videoId);
            if (visResp != null) {
                String h = visResp.optJSONObject("streamingData").optString("hlsManifestUrl", null);
                if (h != null && !h.isEmpty()) {
                    quietVisHls = h;
                    JSONObject vd = visResp.optJSONObject("videoDetails");
                    if (vd != null) {
                        result.put("title", vd.optString("title"));
                        result.put("channel", vd.optString("author"));
                        result.put("durationMs", vd.optLong("lengthSeconds") * 1000);
                    }
                    JSONArray cands = new JSONArray();
                    JSONObject c = new JSONObject();
                    c.put("url", quietVisHls);
                    c.put("kind", "hls");
                    c.put("source", "visionos");
                    cands.put(c);
                    result.put("candidates", cands);
                    if (signedCands != null && signedCands.length() > 0) {
                        cands = prepend(signedCands, cands);
                        result.put("candidates", cands);
                    }
                }
            }
        }
        if (quietVisHls == null) {
        try {
            JSONObject body = clientContext();
            body.put("videoId", videoId);
            body.put("playbackContext", new JSONObject().put("contentPlaybackContext",
                    new JSONObject().put("html5Preference", "HTML5_PREF_WANTS")));
            JSONObject r = innertube("player", body);
            JSONObject vd = r.optJSONObject("videoDetails");
            if (vd != null) {
                result.put("title", vd.optString("title"));
                result.put("channel", vd.optString("author"));
                result.put("durationMs", vd.optLong("lengthSeconds") * 1000);
            }
            JSONObject sd = r.optJSONObject("streamingData");
            JSONArray cands = new JSONArray();
            if (sd != null) {
                // progressive mp4 first: itag 22 (720p), 18 (360p), 37, 59
                JSONArray fmts = sd.optJSONArray("formats");
                if (fmts != null) {
                    // v1.0.48: the preferred height comes first
                    // (VideoQuality.progressivePreference — "auto" keeps
                    // the historical {22, 18, 37, 59, 43} order).
                    int[] prefer = VideoQuality.progressivePreference();
                    for (int want : prefer) {
                        for (int i = 0; i < fmts.length(); i++) {
                            JSONObject f = fmts.optJSONObject(i);
                            if (f.optInt("itag") == want && f.has("url")) {
                                JSONObject c = new JSONObject();
                                c.put("url", f.optString("url"));
                                c.put("kind", "progressive");
                                c.put("itag", want);
                                cands.put(c);
                            }
                        }
                        if (cands.length() > 0) break;
                    }
                }
                String hls = sd.optString("hlsManifestUrl", null);
                if (hls != null && !hls.isEmpty()) {
                    noteHlsManifest(hls);
                    JSONObject c = new JSONObject();
                    c.put("url", hls);
                    c.put("kind", "hls");
                    cands.put(c);
                }
            }
            if (cands.length() == 0) {
                // v1.0.37: the flagged-session signature is ANDROID 200
                // with ZERO usable formats — no throw, so the old code
                // logged nothing and the next diagnosis had no evidence
                // (proven live 2026-11-28 ~20:11: every resolve returned
                // "1 ung vien [hls (invidious)]" with no "visionos LOI"
                // and no "Resolve LOI" anywhere). Record playability +
                // format counts in one line.
                JSONObject ps = r.optJSONObject("playabilityStatus");
                JSONArray af = sd != null ? sd.optJSONArray("adaptiveFormats") : null;
                JSONArray fm = sd != null ? sd.optJSONArray("formats") : null;
                StartupLog.log("Resolve " + videoId + " android: 0 dinh dang, playability="
                        + (ps == null ? "?" : ps.optString("status", "?"))
                        + (ps == null || ps.optString("reason", "").isEmpty() ? "" : " reason=" + ps.optString("reason"))
                        + ", formats=" + (fm == null ? 0 : fm.length())
                        + ", adaptive=" + (af == null ? 0 : af.length()));
            }
            // v1.0.49: diagnostic attempt record for the anonymous
            // ANDROID player call (see resolveAttempts).
            recordAttempt("android", true, "200", cands.length() == 0 ? "0-format" : null);
            result.put("candidates", cands);
            // v1.0.31: VISIONOS HLS FIRST — the original Gathin mechanism
            // (decoded from tvhome-new.apk): two-call visitorData dance,
            // client 101 / 1.02, returns a real 16-variant HLS ladder
            // with AVC 1080p/1080p60. Verified live 2026-11-28:
            // jkVlEvuGjg8 -> AVC 1920x1080@24 (BANDWIDTH=4420108),
            // 4s7OVBc6HBo -> AVC 1920x1080@60 (BANDWIDTH=6293353).
            // Invidious HLS stays SECOND (v1.0.30), progressive itag 18
            // LAST. v1.0.50: NO — Invidious HLS now sits AFTER ANDROID
            // progressive: its segments are IP-bound to the Invidious
            // server and 403 from the box (proven live 2026-11-29
            // 14:30). Invidious progressive stays LAST. A dead
            // VISIONOS + dead Invidious is no regression (360p as
            // today). InnerTube ANDROID only ever returns itag
            // 18 (640x360) with a playable URL — itag 22 is absent and
            // every adaptiveFormat carries NEITHER url NOR
            // signatureCipher (no poToken) — so this upgrade runs
            // whenever the best progressive is itag 18 (or none).
            if (cands.length() == 0 || bestIsItag18(cands)) {
                // v1.0.38: reuse the VISIONOS attempt from above (quiet
                // mode already danced once — do not dance again); the
                // full-ladder mode never attempted it yet, so the
                // ladder calls it here exactly as before.
                String visHls = quietVisHls;
                if (visHls == null && fullLadder) visHls = resolveVisionosHls(videoId);
                JSONObject inv = hlsInvidious(videoId);
                JSONArray merged = new JSONArray();
                if (visHls != null) {
                    JSONObject c = new JSONObject();
                    c.put("url", visHls);
                    c.put("kind", "hls");
                    c.put("source", "visionos");
                    merged.put(c);
                }
                // v1.0.50: ANDROID progressive (itag 22/18, minted by
                // the box) goes BEFORE Invidious HLS. Proven live
                // 2026-11-29 14:30: Invidious HLS segments are bound
                // to the Invidious server's IP, so they 403 from the
                // box even when the manifest loads — the old order
                // (Invidious HLS second, ANDROID progressive after
                // it) played a dead candidate first. Invidious HLS
                // stays only as a late fallback, in case YouTube
                // changes policy.
                for (int i = 0; i < cands.length(); i++) merged.put(cands.optJSONObject(i));
                // v1.0.37: Invidious progressive streams are kept as the
                // LAST candidates even when its HLS is first. Before,
                // the merge took only the HLS and dropped formatStreams,
                // and with ANDROID returning zero candidates the list
                // had a single entry — so the v1.0.35 runtime fallback
                // had nothing to fall back to (proven live 2026-11-28
                // ~20:11: every resolve was "1 ung vien [hls
                // (invidious)]" and every track died on its 403).
                JSONArray invProg = new JSONArray();
                if (inv != null) {
                    JSONArray invCands = inv.optJSONArray("candidates");
                    if (invCands != null && invCands.length() > 0) {
                        JSONObject first = invCands.optJSONObject(0);
                        if (first != null && "hls".equals(first.optString("kind"))) {
                            merged.put(first); // after ANDROID progressive: Invidious HLS
                            StartupLog.log("Resolve " + videoId + " invidious hls: segment gan IP may chu, co the 403");
                            for (int i = 1; i < invCands.length(); i++) invProg.put(invCands.optJSONObject(i));
                        } else if (merged.length() == 0 && cands.length() == 0) {
                            // no visionos, no progressive: use Invidious as-is
                            for (int i = 0; i < invCands.length(); i++) merged.put(invCands.optJSONObject(i));
                        } else {
                            // no HLS from Invidious and the ANDROID (or
                            // VISIONOS) list is non-empty: keep the
                            // Invidious progressive streams as last resort
                            for (int i = 0; i < invCands.length(); i++) invProg.put(invCands.optJSONObject(i));
                        }
                    }
                    if (result.optString("title", "").isEmpty()) {
                        result.put("title", inv.optString("title", ""));
                    }
                }
                for (int i = 0; i < invProg.length(); i++) merged.put(invProg.optJSONObject(i));
                if (merged.length() > 0) { cands = merged; result.put("candidates", cands); }
            }
            // v1.0.36: signed-in candidates first, anonymous ladder after.
            if (signedCands != null && signedCands.length() > 0) {
                cands = prepend(signedCands, cands);
                result.put("candidates", cands);
            }
        } catch (Exception e) {
            // ANDROID player call failed (network/cooling) — the VISIONOS
            // dance is a separate endpoint, so try it before Invidious.
            // v1.0.38: reuse the attempt from above when it already ran.
            recordAttempt("android", false, httpCodeOf(e), null);
            JSONArray fb = new JSONArray();
            String visHls = quietVisHls;
            if (visHls == null && fullLadder) visHls = resolveVisionosHls(videoId);
            if (visHls != null) {
                JSONObject c = new JSONObject();
                c.put("url", visHls);
                c.put("kind", "hls");
                c.put("source", "visionos");
                fb.put(c);
            }
            JSONObject inv = hlsInvidious(videoId);
            if (inv != null) {
                result.put("title", inv.optString("title", ""));
                JSONArray invCands = inv.optJSONArray("candidates");
                if (invCands != null) for (int i = 0; i < invCands.length(); i++) fb.put(invCands.optJSONObject(i));
            }
            // v1.0.36: signed-in candidates first even when the ANDROID
            // player call itself failed — they alone can save the track.
            JSONArray fbAll = prepend(signedCands, fb);
            if (fbAll.length() > 0) { result.put("candidates", fbAll); }
            else {
                StartupLog.log("Resolve " + videoId + " LOI: " + e);
                throw e;
            }
        }
        } // end if (quietVisHls == null) — the quiet path skips the ladder
        if (result.optJSONArray("candidates") == null || result.optJSONArray("candidates").length() == 0) {
            JSONObject oe = oEmbedItem(videoId);
            if (oe != null) result.put("title", oe.optString("title", result.optString("title")));
            StartupLog.log("Resolve " + videoId + " THAT BAI: no playable stream");
            LogUploader.send("RESOLVE-ERR");
            throw new Exception("no playable stream for " + videoId);
        }
        // v1.0.30: NEVER cache a resolve whose chosen (first) candidate
        // is an HLS manifest. The manifest URL carries an expire=
        // timestamp and is minted per request/IP — a cached copy can go
        // stale (and ExoPlayer re-fetches the manifest on every play
        // anyway, so caching buys nothing here). Progressive-only
        // results keep the 10-min direct cache as before.
        JSONArray finalCands = result.optJSONArray("candidates");
        boolean firstIsHls = finalCands != null && finalCands.length() > 0
                && "hls".equals(finalCands.optJSONObject(0).optString("kind"));
        if (!firstIsHls) putCached(directCache, videoId, result.toString(), DIRECT_TTL_MS);
        // Name the chosen path in the log (first candidate is the one
        // MesuPlayer plays): e.g. "hls itag (invidious)" when the
        // Invidious manifest wins, "progressive itag18" otherwise.
        StringBuilder desc = new StringBuilder();
        if (finalCands != null) for (int i = 0; i < finalCands.length(); i++) {
            JSONObject c = finalCands.optJSONObject(i);
            if (c == null) continue;
            if (desc.length() > 0) desc.append(", ");
            desc.append(c.optString("kind"));
            if (c.has("itag")) desc.append(" itag").append(c.optString("itag"));
            if (c.has("source")) desc.append(" (").append(c.optString("source")).append(")");
        }
        StartupLog.log("Resolve " + videoId + " OK: " + finalCands.length()
                + " ung vien [" + desc + "], '" + result.optString("title") + "'");
        return result;
    }

    /** Best InnerTube progressive is itag 18 (640x360)? The prefer loop
     * breaks after the first itag with candidates, so every candidate
     * carries the same itag — checking the first is enough. */
    private static boolean bestIsItag18(JSONArray cands) {
        if (cands == null || cands.length() == 0) return false;
        JSONObject first = cands.optJSONObject(0);
        return first != null && first.optInt("itag", -1) == 18;
    }

    private JSONObject hlsInvidious(String videoId) {
        for (String host : INVIDIOUS) {
            try {
                String s = fetchText(host + "/api/v1/videos/" + videoId, null);
                JSONObject o = new JSONObject(s);
                JSONArray cands = new JSONArray();
                // v1.0.30: prefer the hlsUrl master manifest FIRST — it
                // carries every quality incl. 1080p (verified live: the
                // jkVlEvuGjg8 manifest has RESOLUTION=1920x1080 with
                // absolute youtube.com variant URIs). formatStreams tops
                // out at 720p. v1.0.37: formatStreams are ALWAYS collected
                // after the HLS (they used to be skipped whenever an
                // hlsUrl existed) — they are the last-resort candidates
                // that keep a track alive when every HLS 403s (the
                // resolve() merge appends them LAST). "source" tags the
                // candidate for the resolve log.
                String hls = o.optString("hlsUrl", null);
                if (hls != null && !hls.isEmpty()) {
                    JSONObject c = new JSONObject();
                    c.put("url", hls.startsWith("http") ? hls : host + hls);
                    c.put("kind", "hls");
                    c.put("source", "invidious");
                    cands.put(c);
                }
                JSONArray fs = o.optJSONArray("formatStreams");
                if (fs != null) {
                    for (int i = 0; i < fs.length(); i++) {
                        JSONObject f = fs.optJSONObject(i);
                        if (f.has("url")) {
                            JSONObject c = new JSONObject();
                            c.put("url", f.optString("url"));
                            c.put("kind", "progressive");
                            c.put("itag", f.optString("itag"));
                            c.put("source", "invidious");
                            cands.put(c);
                        }
                    }
                }
                if (cands.length() > 0) {
                    JSONObject r = new JSONObject();
                    r.put("title", o.optString("title"));
                    r.put("candidates", cands);
                    recordAttempt("invidious", true, "200", host);
                    return r;
                }
            } catch (Exception ignored) { }
        }
        recordAttempt("invidious", false, "", "all-failed");
        return null;
    }

    private String getCached(java.util.Map<String, CacheEntry> m, String k) {
        CacheEntry e = m.get(k);
        if (e != null && System.currentTimeMillis() < e.until) return e.json;
        m.remove(k);
        return null;
    }
    private void putCached(java.util.Map<String, CacheEntry> m, String k, String j, long ttl) {
        m.put(k, new CacheEntry(j, System.currentTimeMillis() + ttl));
    }

    /** Extract a YouTube video id from watch/shorts/embed/live/youtu.be links. */
    public static String extractId(String text) {
        if (text == null) return null;
        text = text.trim();
        if (text.matches("[A-Za-z0-9_-]{11}")) return text;
        try {
            java.util.regex.Matcher m;
            m = java.util.regex.Pattern.compile("[?&]v=([A-Za-z0-9_-]{11})").matcher(text);
            if (m.find()) return m.group(1);
            m = java.util.regex.Pattern.compile("youtu\\.be/([A-Za-z0-9_-]{11})").matcher(text);
            if (m.find()) return m.group(1);
            m = java.util.regex.Pattern.compile("/(shorts|embed|live|v)/([A-Za-z0-9_-]{11})").matcher(text);
            if (m.find()) return m.group(2);
        } catch (Exception ignored) { }
        return null;
    }
}
