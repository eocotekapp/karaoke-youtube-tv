package vn.karaoke.youtube;

import android.net.Uri;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSourceException;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource;
import com.google.android.exoplayer2.upstream.HttpUtil;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * v1.0.51: minimal ExoPlayer HttpDataSource on the app's SHARED OkHttp
 * client (HttpClients.youtubeCallFactory() — Ipv4FirstDns, 15 s connect /
 * 30 s read, Accept-Encoding identity). Replaces the ExoPlayer
 * extension-okhttp OkHttpDataSource, which is what CRASHED v1.0.50 on
 * every video open: the extension loads Guava's SettableFuture at
 * runtime (its OkHttpDataSource uses it for the async call), but the
 * manual build never shipped Guava's failureaccess artifact, so
 * AbstractFuture's signatures cannot resolve —
 * "NoClassDefFoundError: Failed resolution of:
 * Lcom/google/common/util/concurrent/SettableFuture" (box logs
 * 2026-11-29 15:11:18/15:11:52/15:11:53, right after "da chuan bi
 * xong, dang phat"). Nothing in this class touches Guava at all:
 * call.execute() is synchronous, Range is built with HttpUtil, and
 * the only OkHttp types used are Call/Request/Response (already in
 * the app since v1.0.50 for YoutubeApi).
 *
 * Behaviour mirrors the extension's open() (verified against the
 * 2.19.1 AAR with javap): Range via HttpUtil, 416 + Content-Range
 * document-size == position opens with length 0, non-2xx reads the
 * error body and throws InvalidResponseCodeException, 200 + position
 * &gt; 0 skips the body forward, getUri() returns the final URL after
 * redirects. No content-type check (same as the extension default).
 */
public class MesuOkHttpDataSource extends BaseDataSource implements HttpDataSource {

    /** Same shape as OkHttpDataSource.Factory: chaining setUserAgent,
     * setDefaultRequestProperties, createDataSource. */
    public static class Factory implements HttpDataSource.Factory {
        private final Call.Factory callFactory;
        private String userAgent;
        private final HttpDataSource.RequestProperties defaultRequestProperties =
                new HttpDataSource.RequestProperties();

        public Factory(Call.Factory callFactory) {
            this.callFactory = callFactory;
        }

        public Factory setUserAgent(String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        @Override
        public Factory setDefaultRequestProperties(Map<String, String> defaultRequestProperties) {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties);
            return this;
        }

        @Override
        public MesuOkHttpDataSource createDataSource() {
            return new MesuOkHttpDataSource(callFactory, userAgent, defaultRequestProperties);
        }
    }

    private final Call.Factory callFactory;
    private final String userAgent;
    private final HttpDataSource.RequestProperties defaultRequestProperties;
    private final HttpDataSource.RequestProperties requestProperties =
            new HttpDataSource.RequestProperties();

    private DataSpec dataSpec;
    private Response response;
    private InputStream inputStream;
    private long bytesToRead = 0;
    private long bytesRemaining = 0;
    private boolean transferStartedFlag = false;

    public MesuOkHttpDataSource(Call.Factory callFactory, String userAgent,
                                HttpDataSource.RequestProperties defaultRequestProperties) {
        super(true);
        this.callFactory = callFactory;
        this.userAgent = userAgent;
        this.defaultRequestProperties = defaultRequestProperties;
    }

    /** 2-arg form (same shape as the extension's constructor) — empty
     * default request properties. */
    public MesuOkHttpDataSource(Call.Factory callFactory, String userAgent) {
        this(callFactory, userAgent, new HttpDataSource.RequestProperties());
    }

    @Override
    public Uri getUri() {
        if (response == null) return dataSpec == null ? null : dataSpec.uri;
        return Uri.parse(response.request().url().toString());
    }

    @Override
    public int getResponseCode() {
        return response == null ? -1 : response.code();
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        if (response == null) return new HashMap<String, List<String>>();
        return response.headers().toMultimap();
    }

    @Override
    public void setRequestProperty(String name, String value) {
        requestProperties.set(name, value);
    }

    @Override
    public void clearRequestProperty(String name) {
        requestProperties.remove(name);
    }

    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
    }

    @Override
    public long open(DataSpec dataSpec) throws HttpDataSourceException {
        this.dataSpec = dataSpec;
        transferInitializing(dataSpec);
        Request request = buildRequest(dataSpec);
        Response response = null;
        try {
            response = callFactory.newCall(request).execute();
        } catch (IOException e) {
            throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }
        this.response = response;
        int responseCode = response.code();
        String responseMessage = response.message();
        if (!response.isSuccessful()) {
            // 416 with the document size == position means "already at
            // the end" — open with nothing left to read (the extension
            // returns the length in that case; 0 here is equivalent for
            // a range that starts exactly at EOF).
            if (responseCode == 416) {
                long documentSize = HttpUtil.getDocumentSize(
                        response.header("Content-Range"));
                if (documentSize == dataSpec.position) {
                    closeResponseQuietly();
                    this.response = null;
                    bytesToRead = 0;
                    bytesRemaining = 0;
                    transferStarted(dataSpec);
                    transferStartedFlag = true;
                    return 0;
                }
            }
            byte[] errorBody = readErrorBody(response);
            closeResponseQuietly();
            this.response = null;
            DataSourceException cause = null;
            if (responseCode == 416) {
                cause = new DataSourceException(DataSourceException.POSITION_OUT_OF_RANGE);
            }
            throw new InvalidResponseCodeException(responseCode, responseMessage, cause,
                    response.headers().toMultimap(), dataSpec, errorBody);
        }
        // 200 + position > 0: the server ignored the Range — skip forward.
        long contentLength = -1;
        try {
            String cl = response.header("Content-Length");
            if (cl != null) contentLength = Long.parseLong(cl);
        } catch (Exception ignored) { }
        try {
            inputStream = response.body().byteStream();
        } catch (Exception e) {
            closeResponseQuietly();
            this.response = null;
            throw HttpDataSourceException.createForIOException(
                    new IOException("no body", e), dataSpec, HttpDataSourceException.TYPE_OPEN);
        }
        if (responseCode == 200 && dataSpec.position > 0) {
            try {
                skipFully(dataSpec.position);
            } catch (IOException e) {
                closeResponseQuietly();
                this.response = null;
                throw HttpDataSourceException.createForIOException(
                        e, dataSpec, HttpDataSourceException.TYPE_OPEN);
            }
        }
        if (dataSpec.length != C.LENGTH_UNSET) {
            bytesToRead = dataSpec.length;
        } else if (contentLength != -1) {
            bytesToRead = contentLength - (responseCode == 200 ? dataSpec.position : 0);
            if (bytesToRead < 0) bytesToRead = 0;
        } else {
            bytesToRead = C.LENGTH_UNSET;
        }
        bytesRemaining = bytesToRead;
        transferStarted(dataSpec);
        transferStartedFlag = true;
        return bytesToRead;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws HttpDataSourceException {
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
        int toRead = length;
        if (bytesRemaining != C.LENGTH_UNSET) {
            toRead = (int) Math.min(length, bytesRemaining);
        }
        int read;
        try {
            read = inputStream.read(buffer, offset, toRead);
        } catch (IOException e) {
            throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_READ);
        }
        if (read == -1) return C.RESULT_END_OF_INPUT;
        if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= read;
        bytesTransferred(read);
        return read;
    }

    @Override
    public void close() throws HttpDataSourceException {
        closeResponseQuietly();
        inputStream = null;
        response = null;
        if (transferStartedFlag) {
            transferStartedFlag = false;
            transferEnded();
        }
    }

    private Request buildRequest(DataSpec dataSpec) {
        Request.Builder b = new Request.Builder().url(dataSpec.uri.toString());
        if (userAgent != null) b.header("User-Agent", userAgent);
        Map<String, String> defaults = defaultRequestProperties.getSnapshot();
        for (Map.Entry<String, String> e : defaults.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        Map<String, String> props = requestProperties.getSnapshot();
        for (Map.Entry<String, String> e : props.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        if (dataSpec.httpRequestHeaders != null) {
            for (Map.Entry<String, String> e : dataSpec.httpRequestHeaders.entrySet()) {
                b.header(e.getKey(), e.getValue());
            }
        }
        if (dataSpec.position != 0 || dataSpec.length != C.LENGTH_UNSET) {
            b.header("Range", HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length));
        }
        String method = DataSpec.getStringForHttpMethod(dataSpec.httpMethod);
        if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_POST && dataSpec.httpBody != null) {
            b.method(method, RequestBody.create(dataSpec.httpBody, null));
        } else if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_POST) {
            b.method(method, RequestBody.create(new byte[0], null));
        } else {
            b.method(method, null);
        }
        return b.build();
    }

    private void skipFully(long n) throws IOException {
        long remaining = n;
        byte[] skip = new byte[4096];
        while (remaining > 0) {
            int r = inputStream.read(skip, 0, (int) Math.min(skip.length, remaining));
            if (r == -1) break;
            remaining -= r;
        }
    }

    /** Error body, capped at 16 KB (the extension reads it fully; a
     * hostile error page must not OOM the player thread). */
    private byte[] readErrorBody(Response response) {
        try {
            InputStream in = response.body().byteStream();
            byte[] buf = new byte[16384];
            int total = 0, r;
            while (total < buf.length && (r = in.read(buf, total, buf.length - total)) != -1) {
                total += r;
            }
            byte[] out = new byte[total];
            System.arraycopy(buf, 0, out, 0, total);
            return out;
        } catch (Exception ignored) {
            return new byte[0];
        }
    }

    private void closeResponseQuietly() {
        try { if (inputStream != null) inputStream.close(); } catch (Exception ignored) { }
        try { if (response != null) response.close(); } catch (Exception ignored) { }
        inputStream = null;
    }
}
