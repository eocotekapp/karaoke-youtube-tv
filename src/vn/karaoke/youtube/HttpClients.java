package vn.karaoke.youtube;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * v1.0.50: ONE shared OkHttpClient for every YouTube request in the
 * app — InnerTube (YoutubeApi), media (ExoPlayer via OkHttpDataSource)
 * and the local /stream proxy (RemoteServer). One client = one DNS
 * policy (Ipv4FirstDns) and one connection pool, so the IP that mints
 * a stream URL is the IP that fetches its segments.
 *
 * Deliberately NOT used for Pinggy, log uploads or APK downloads
 * (PinggyTunnel / LogUploader / UpdateChecker keep their own
 * HttpURLConnection clients — those are not YouTube and must not
 * change). Timeouts mirror the old HttpURLConnection values
 * (15 s connect / 30 s read). An interceptor forces
 * "Accept-Encoding: identity" so no response is ever transparently
 * gunzipped (the old HttpURLConnection path never asked for gzip,
 * and the /stream proxy must forward Content-Length verbatim).
 */
public final class HttpClients {
    private HttpClients() { }

    private static volatile OkHttpClient YOUTUBE;

    public static OkHttpClient youtube() {
        OkHttpClient c = YOUTUBE;
        if (c == null) {
            synchronized (HttpClients.class) {
                c = YOUTUBE;
                if (c == null) {
                    c = new OkHttpClient.Builder()
                            .dns(Ipv4FirstDns.INSTANCE)
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .readTimeout(30, TimeUnit.SECONDS)
                            .writeTimeout(20, TimeUnit.SECONDS)
                            .addInterceptor(new Interceptor() {
                                @Override
                                public Response intercept(Chain chain) throws IOException {
                                    Request r = chain.request().newBuilder()
                                            .header("Accept-Encoding", "identity")
                                            .build();
                                    return chain.proceed(r);
                                }
                            })
                            .build();
                    YOUTUBE = c;
                }
            }
        }
        return c;
    }

    /** Same client as a Call.Factory for ExoPlayer's OkHttpDataSource. */
    public static Call.Factory youtubeCallFactory() {
        return youtube();
    }
}
