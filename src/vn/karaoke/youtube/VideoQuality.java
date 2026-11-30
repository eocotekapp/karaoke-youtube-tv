package vn.karaoke.youtube;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;

/**
 * v1.0.48: video quality setting ("Chất lượng video" in the panel
 * Settings tab) + the REAL playback quality shown in Now Playing.
 *
 * The setting is one string in SharedPreferences ("karaoke_prefs",
 * key "video_quality"), values: "auto", "144p", "240p", "360p",
 * "480p", "720p", "1080p", "1080p60", "1440p", "1440p60". Default
 * when nothing is saved is "1080p60" (the user's choice). It is
 * enforced at the ONE place that decides what actually plays:
 * ExoPlayer's DefaultTrackSelector parameters — the HLS master
 * manifest carries all variants, so the track selector (not the URL)
 * picks the variant. Fixed heights use maxVideoSize; 1080p caps the
 * frame rate at 30 so the 60fps variant is excluded; 1080p60 floors
 * the frame rate at 50 so the 60fps variant wins when the video has
 * one. setExceedVideoConstraintsIfNecessary(true) is always on: a
 * video that has NO variant matching the choice (e.g. 1080p60 on a
 * 720p-only video) still plays its best available instead of going
 * black. The 12 Mbps cap is unchanged for 1080p and below
 * (1080p60 variants run ~6-8 Mbps).
 *
 * v1.0.62 (2K): "1440p" / "1440p60" added. PROVEN live 2026-11-30:
 * the VISIONOS HLS master manifest carries a real 2560x1440@60
 * variant (BANDWIDTH=14050349, ~14 Mbps — ABOVE the old 12 Mbps
 * cap, so the cap is raised per-quality below) and even 3840x2160.
 * The track selector is still the enforcement point — no URL
 * change. "auto" still caps at 1080p (the default stays 1080p60);
 * 2K is opt-in only.
 *
 * The resolve ladder (YoutubeApi) reads the in-memory mirror
 * current() — no Context plumbing — only to ORDER progressive
 * candidates by preferred height; the HLS URL itself never changes
 * with quality, and the track selector remains the enforcement point.
 *
 * label()/fpsSuffix() describe what is REALLY playing (from
 * onVideoSizeChanged + getVideoFormat().frameRate): e.g. "1080p60",
 * "720p", "360p". The panel shows that label, never the setting.
 */
public class VideoQuality {
    public static final String PREFS = "karaoke_prefs";
    public static final String KEY = "video_quality";
    public static final String DEFAULT = "1080p60";
    public static final String[] VALUES =
            {"auto", "144p", "240p", "360p", "480p", "720p", "1080p", "1080p60",
             "1440p", "1440p60"}; // v1.0.62: 2K (2560x1440) options
    private static final int MAX_BITRATE = 12000000; // 12 Mbps, unchanged since v1.0.17
    // v1.0.62: 1440p variants run above the 12 Mbps cap (measured
    // 2026-11-30: 1440p60 BANDWIDTH=14050349), so 2K gets its own
    // higher caps. 2160p60 (~28 Mbps) stays excluded — no 4K option.
    private static final int MAX_BITRATE_1440 = 20000000; // 20 Mbps
    private static final int MAX_BITRATE_1440_60 = 25000000; // 25 Mbps

    /** In-memory mirror of the pref, so YoutubeApi (no Context) can
     * order progressive candidates by preferred height. Updated by
     * init()/set()/get(); defaults to DEFAULT until read. */
    private static volatile String current = DEFAULT;

    public static boolean isValid(String q) {
        if (q == null) return false;
        for (String v : VALUES) if (v.equals(q)) return true;
        return false;
    }

    public static String get(Context ctx) {
        try {
            String q = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY, DEFAULT);
            if (!isValid(q)) q = DEFAULT;
            current = q;
            return q;
        } catch (Exception e) {
            return DEFAULT;
        }
    }

    /** Read once at startup (PlayerService) so current() is correct
     * before any set(). */
    public static void init(Context ctx) { get(ctx); }

    /** Persist + update the mirror. Unknown values are ignored. */
    public static void set(Context ctx, String q) {
        if (!isValid(q)) return;
        current = q;
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putString(KEY, q).apply();
        } catch (Exception ignored) { }
    }

    /** The setting, without Context (YoutubeApi resolve ladder). */
    public static String current() { return current; }

    /** Preferred height in pixels, or 0 for "auto" (no preference). */
    public static int heightFor(String q) {
        if ("144p".equals(q)) return 144;
        if ("240p".equals(q)) return 240;
        if ("360p".equals(q)) return 360;
        if ("480p".equals(q)) return 480;
        if ("720p".equals(q)) return 720;
        if ("1080p".equals(q) || "1080p60".equals(q)) return 1080;
        if ("1440p".equals(q) || "1440p60".equals(q)) return 1440;
        return 0;
    }

    /** Progressive itag preference order for the full resolve ladder
     * (itag 22 = 720p, 18 = 360p, 37 = 1080p, 59 = 480p, 43 = 360p).
     * The preferred height comes first; "auto" keeps the historical
     * order {22, 18, 37, 59, 43}. 144p/240p have no progressive itag,
     * so the lowest progressive comes first.
     * v1.0.62: YouTube has NO progressive 1440p itag (progressive
     * muxed formats top out at itag 37 = 1080p) — the 1440p track
     * comes from the HLS adaptive ladder only. For a 1440p choice
     * the progressive fallback is therefore the best progressive
     * there is (itag 37 first), exactly as the HLS-first order
     * already plays it when the manifest has no 1440p variant. */
    public static int[] progressivePreference() {
        int h = heightFor(current());
        if (h == 1440) return new int[]{37, 22, 59, 18, 43};
        if (h == 1080) return new int[]{37, 22, 59, 18, 43};
        if (h == 720) return new int[]{22, 37, 59, 18, 43};
        if (h == 480) return new int[]{59, 22, 37, 18, 43};
        if (h == 360) return new int[]{18, 43, 22, 59, 37};
        if (h == 240 || h == 144) return new int[]{18, 43, 59, 22, 37};
        return new int[]{22, 18, 37, 59, 43};
    }

    /** Track-selector parameters enforcing a quality choice. */
    public static DefaultTrackSelector.Parameters selectorParams(String q) {
        // v1.0.62: 2K variants run above the 12 Mbps cap (1440p60
        // measured at ~14 Mbps), so the cap is per-quality; the
        // 12 Mbps cap for 1080p and below is unchanged.
        int maxBitrate = MAX_BITRATE;
        if ("1440p".equals(q)) maxBitrate = MAX_BITRATE_1440;
        else if ("1440p60".equals(q)) maxBitrate = MAX_BITRATE_1440_60;
        DefaultTrackSelector.Parameters.Builder b =
                new DefaultTrackSelector.Parameters.Builder()
                        .setMaxVideoBitrate(maxBitrate)
                        .setExceedVideoConstraintsIfNecessary(true);
        int h = heightFor(q);
        if (h == 144) b.setMaxVideoSize(256, 144);
        else if (h == 240) b.setMaxVideoSize(426, 240);
        else if (h == 360) b.setMaxVideoSize(640, 360);
        else if (h == 480) b.setMaxVideoSize(854, 480);
        else if (h == 720) b.setMaxVideoSize(1280, 720);
        else if (h == 1080) b.setMaxVideoSize(1920, 1080);
        else if (h == 1440) b.setMaxVideoSize(2560, 1440);
        else b.setMaxVideoSize(1920, 1080); // "auto": same ceiling as before
        if ("1080p".equals(q)) b.setMaxVideoFrameRate(30);
        else if ("1080p60".equals(q)) b.setMinVideoFrameRate(50);
        else if ("1440p".equals(q)) b.setMaxVideoFrameRate(30);
        else if ("1440p60".equals(q)) b.setMinVideoFrameRate(50);
        return b.build();
    }

    /** "p60" / "p50" for high-frame-rate video, "" otherwise — the
     * suffix used in the "Video: 1920x1080p60" log line. */
    public static String fpsSuffix(float fps) {
        if (fps >= 50) return "p" + Math.round(fps);
        return "";
    }

    /** Real-quality label from the actual track: "1440p60", "1440p",
     * "1080p60", "1080p", "720p", "480p", "360p", "240p", "144p",
     * "" when unknown. */
    public static String label(int w, int h, float fps) {
        if (h <= 0) return "";
        String base;
        if (h >= 1440) base = "1440p";
        else if (h >= 1080) base = "1080p";
        else if (h >= 720) base = "720p";
        else if (h >= 480) base = "480p";
        else if (h >= 360) base = "360p";
        else if (h >= 240) base = "240p";
        else base = "144p";
        if (fps >= 50) return base + Math.round(fps);
        return base;
    }
}
