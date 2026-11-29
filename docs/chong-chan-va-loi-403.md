# Chống chặn và lỗi 403 — cách app đã sửa (và cách khắc phục khi gặp lại)

Tài liệu này ghi lại những gì đã đo được thật trên TV box FPT Play 650 (Android 11,
32-bit) ngày 29/11/2026, không phải suy đoán. Mỗi cơ chế chặn bên dưới đều có bằng
chứng log hoặc đo mạng đi kèm.

## 1. YouTube / Google chặn bằng những cách nào

### 1.1. Đoạn video (.ts) gắn chặt với IP, playlist (.m3u8) thì không

- Thử từ máy khác (VM, 29/11 ~14:20): lấy URL đoạn video (.ts) mà trong đó có nhúng
  IP khác → **403**. Nhúng đúng IP của máy mình → **206** (phát được). Lấy playlist
  (.m3u8) từ IP khác → vẫn **200/206**.
- Hệ quả: **Invidious HLS không bao giờ phát được từ box** — đoạn video của nó gắn
  với IP của máy chủ Invidious, không phải IP của box. Invidious chỉ dùng được để
  tìm kiếm / lấy thông tin, không dùng để phát.
- Chỉ những link do **chính box tự tạo** (tự resolve) mới phát được.

### 1.2. Box chạy cả IPv4 lẫn IPv6, request đi lung tung

- Box có cả IPv4 và IPv6. Request lấy thông tin video và request tải đoạn video có
  thể đi ra bằng **2 đường khác nhau** (IPv4 lúc, IPv6 lúc — trình duyệt/máy tự chọn
  đường nhanh hơn, gọi là Happy Eyeballs).
- Vì đoạn video gắn với IP (mục 1.1), lúc IP lấy link khác IP tải đoạn → **403**.
- Đây là lý do lỗi xảy ra **lúc được lúc không, theo từng video** — không phải do
  video đó bị gì.

### 1.3. Đăng nhập rồi vẫn bị 403 (cơ chế riêng)

- Đã đăng nhập Google thành công (tài khoản tracthong009@gmail.com, token còn hạn),
  nhưng các client WEB, TVHTML5, ANDROID kèm token vẫn trả **403** (log 13:18,
  14:13, 14:30, 14:31, 15:11, 15:47 ngày 29/11).
- Nghi là Google kiểm tra bot theo tài khoản / theo client, **không phải do IP** —
  vì đã ghim IPv4 rồi mà lỗi này vẫn còn.
- Đăng nhập **không sửa được chất lượng**: video Độ Mixi GTA (5,9 giờ) sau khi đăng
  nhập vẫn 403 rồi rớt xuống 256x144.

### 1.4. YouTube bóp việc cấp đoạn mới sau vài tiếng dùng

- Hiện tượng "dùng vài tiếng thì hỏng" (log 14:13–14:14): video mới resolve thì
  web 403 + tvhtml5 403 + VISIONOS HLS lấy được playlist nhưng đoạn video 403 +
  resolve lại vẫn 403 + proxy cũng 403 → báo lỗi. Cùng lúc đó, video GTA cũ
  resolve lại vẫn phát bình thường.
- Đã kiểm tra: `visitorData` chỉ nằm trong RAM, mỗi lần resolve tạo mới hoàn toàn;
  kết quả HLS không hề cache — nên **không phải do session cũ / cache hỏng**.
- Thử từ mạng khác: cả 2 video đều resolve tốt. Kết luận: YouTube bóp việc cấp
  đoạn mới cho box sau vài tiếng dùng, trong khi luồng đang chạy vẫn chảy tiếp.
- Lỗi nằm ở chỗ: app thử lại thì **thử đúng nguồn đã chết**, thay vì đổi nguồn.

### 1.5. WARP chết ngầm (tunnel báo UP nhưng không có mạng)

- Bật WARP: app báo tunnel UP, nhưng resolve treo 45 giây, không có log nào.
  Tắt WARP: mọi thứ sống lại ngay.
- `GoBackend.setState(UP)` chỉ chứng minh interface đã bật, **không chứng minh
  đã bắt tay xong và có mạng ra ngoài**. Đây là lỗi chết ngầm nguy hiểm nhất vì
  không để lại dấu vết.

### 1.6. Google chặn đăng nhập kiểu TV (đòi secret)

- Đăng nhập bằng mã TV (google.com/device): xin mã thì **không cần secret**
  (HTTP 200, có mã), nhưng lúc đổi mã lấy token Google bắt buộc phải có
  `client_secret`, không có là **HTTP 400 "Missing required parameter:
  client_secret"** — đã thử live 2 lần + tự kiểm chứng lại, cả 2 kiểu grant đều vậy.
- Đường `youtube.com/activate` **bị cấm** (mạo danh SmartTube) — không bao giờ dùng.
  Đường Lounge / "Link with TV code" không phải là đăng nhập — không dùng.

## 2. App đã sửa như thế nào (đối chiếu từng mục)

| Vấn đề | Cách sửa | Bản |
|---|---|---|
| Đoạn video gắn IP (1.1) | Thang resolve: VISIONOS (không đăng nhập) → Invidious HLS → itag 18. Chỉ phát link do chính box tạo. Invidious chỉ để tìm kiếm, không để phát. | từ đầu, làm rõ 29/11 |
| IPv4/IPv6 lung tung (1.2) | **Ghim IPv4** cho mọi request YouTube và tải đoạn (`Ipv4FirstDns`). | v1.0.50 ghim, v1.0.51 sửa crash (thiếu thư viện Guava) |
| Thử lại trúng nguồn chết (1.4) | **Thử lại thì đổi nguồn**: resolve lại bằng toàn bộ thang, tối đa 3 lần/bài; thêm endpoint `/api/resolve/test` để kiểm tra từng video. | v1.0.49 |
| Đăng nhập rồi vẫn 403 (1.3) | Không cố đăng nhập để sửa chất lượng nữa. Thang resolve luôn có đường không đăng nhập để rớt xuống khi đường đăng nhập 403. | v1.0.49 |
| WARP chết ngầm (1.5) | **Tự kiểm tra đường ra** (gọi api.ipify.org), chết thì tự tắt WARP; giới hạn resolve 25 giây; watchdog 60 giây. Hiện WARP đang TẮT trên box. | v1.0.52 |
| Đăng nhập kiểu TV đòi secret (1.6) | **Secret nằm trên relay Cloudflare** (Worker `karaoke-auth`, biến mã hóa `GOOGLE_CLIENT_SECRET`). App xin mã trực tiếp từ Google (không cần secret), đổi mã và làm mới token qua relay. App, repo, chat không chứa secret. | v1.0.61 |
| Kỷ luật request | Giới hạn thời gian và số lần thử, không cào dữ liệu, dùng đúng API InnerTube với client chính chủ (ANDROID/WEB/TVHTML5/VISIONOS), không dùng client của app khác. | xuyên suốt |

## 3. Gặp lại lỗi 403 thì khắc phục thế nào

1. **Xem log trước**: 403 xảy ra ở bước nào — lúc resolve, lúc tải đoạn, hay lúc
   đã đăng nhập? Mỗi bước có nguyên nhân khác nhau, đừng đoán.
2. **403 lúc tải đoạn (.ts)**: đổi nguồn resolve (thử lại để app chạy hết thang),
   kiểm tra đã ghim IPv4 chưa, tắt WARP thử xem có sống lại không.
3. **403 dù đã đăng nhập**: đó là cơ chế riêng của Google (mục 1.3), không phải
   do mạng nhà. Để app rớt xuống đường không đăng nhập; đăng nhập lại không sửa
   được lỗi này.
4. **"Dùng vài tiếng thì hỏng"**: YouTube đang bóp cấp đoạn mới cho IP của box.
   Resolve lại với thang đầy đủ (đổi nguồn), hoặc đợi rồi thử lại. Đây là giới
   hạn từ phía YouTube, app chỉ giảm nhẹ được, không hết hẳn.
5. **Đăng nhập bằng mã TV lỗi**: mở `https://karaoke-auth.tracthong2001.workers.dev/health`
   xem `secret_configured` có phải `true` không. Nếu `false` là secret trên relay
   chưa được đặt — đặt lại secret (xem mục 2, bản v1.0.61).
6. **Không thấy log gì mà app đứng im**: nghi WARP chết ngầm (mục 1.5) — kiểm tra
   trạng thái WARP và đường ra ngoài trước tiên.

## 4. Cái chưa sửa được (giới hạn thật)

- Đăng nhập rồi vẫn 403 thỉnh thoảng (mục 1.3): cơ chế của Google, chưa hiểu hết,
  chỉ có đường vòng (dùng thang không đăng nhập).
- Bóp cấp đoạn sau vài tiếng (mục 1.4): app giảm nhẹ bằng cách đổi nguồn, không
  triệt tiêu được vì đó là giới hạn từ phía YouTube.
- App Google chưa được xác minh (scope `youtube.readonly` nhạy cảm): giới hạn
  100 lượt đăng nhập — đủ dùng cá nhân, muốn nhiều người dùng phải làm xác minh
  với Google.
- WARP đang tắt: đổi IP qua WARP chưa dùng được trên box (chết ngầm, mục 1.5).

## 5. Source kèm theo (code thật trong repo)

Mục này trích đúng code đang chạy trên bản v1.0.61 (commit e38bb03c trở đi).
Đường dẫn tính từ gốc repo `eocotekapp/karaoke-youtube-tv`.

### 5.1. Ghim IPv4 — `src/vn/karaoke/youtube/Ipv4FirstDns.java` (toàn bộ file)

```java
public final class Ipv4FirstDns implements Dns {
    public static final Ipv4FirstDns INSTANCE = new Ipv4FirstDns();

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        List<InetAddress> all = Dns.SYSTEM.lookup(hostname);
        if (all == null || all.isEmpty()) return all;
        List<InetAddress> v4 = new ArrayList<InetAddress>();
        List<InetAddress> rest = new ArrayList<InetAddress>();
        for (InetAddress a : all) {
            if (a instanceof Inet4Address) v4.add(a);
            else rest.add(a);
        }
        if (v4.isEmpty()) return all; // host chỉ có IPv6 thì giữ nguyên
        v4.addAll(rest);
        return v4;
    }
}
```

Nối vào client dùng chung trong `src/vn/karaoke/youtube/HttpClients.java`:

```java
c = new OkHttpClient.Builder()
        .dns(Ipv4FirstDns.INSTANCE)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
```

Client này dùng cho YoutubeApi, ExoPlayer (qua `MesuOkHttpDataSource`) và
proxy `/stream` — tức là mọi đường đi của YouTube đều qua 1 IP duy nhất.

### 5.2. Thang resolve — `src/vn/karaoke/youtube/YoutubeApi.java`

Thứ tự trong `resolveInner(videoId, fullLadder)`:

1. **Đăng nhập trước** (`resolveSignedIn` — WEB rồi TVHTML5): ứng viên của nó
   xếp lên đầu. Hỏng thì không sao — thang dưới chạy y như cũ, và ứng viên
   đăng nhập mà phát lỗi thì vẫn rớt xuống visionos/invidious lúc phát
   ("NEVER fails a song because sign-in exists").
2. **VISIONOS HLS** (đường lặng — `resolveVisionosPlayer`, client VISIONOS,
   UA Safari).
3. **ANDROID** (player thường) → **Invidious HLS** → **progressive**
   (itag 22/18/37/59, mp4 trực tiếp) cuối cùng.
4. `fullLadder = true` (lúc thử lại sau 403) thì bỏ qua đường lặng và chạy
   hết thang.

Thử lại sau 403 — `src/vn/karaoke/youtube/MesuPlayer.java`
(`onPlayerError`, tối đa 3 lần/bài, mỗi lần chạy hết thang chứ không thử lại
đúng URL đã chết):

```java
if (!hlsPlayedOnce && hls403RetryCount < 3 && isHttp403(error)) {
    hls403RetryCount++;
    // ... re-resolve với FULL ladder (không phải thử lại URL cũ)
}
```

### 5.3. WARP tự kiểm tra đường ra — `src/vn/karaoke/youtube/WarpManager.java`

Một lần probe là 1 GET nhỏ tới `api.ipify.org` qua tunnel (5 giây nối + 5 giây
đọc), trả về IP ra ngoài, hoặc null nếu không có gì trả lại:

```java
private String probeEgressIp() {
    c = (HttpURLConnection) new URL("https://api.ipify.org").openConnection();
    c.setConnectTimeout(5000);
    c.setReadTimeout(5000);
    if (c.getResponseCode() == 200) { /* đọc IP, trả về */ }
    return null;
}
```

Kiểm chứng sau khi tunnel báo UP — thử tối đa 3 lần (~15 giây), hỏng thì coi
như tunnel chết (tự tắt WARP, không tin chữ UP):

```java
private String verifyEgressSync() {
    for (int i = 0; i < 3; i++) {
        String ip = probeEgressIp();
        if (ip != null) return ip;
        StartupLog.log("WARP: kiem tra egress lan " + (i + 1) + "/3 khong co tra loi");
    }
    return null;
}
```

Ngoài ra còn watchdog 60 giây khi WARP đang bật: probe hỏng liên tiếp thì
tự tắt.

### 5.4. Đăng nhập bằng mã TV qua relay — `src/vn/karaoke/youtube/DeviceAuth.java`

App **không bao giờ** chứa secret. Xin mã đi thẳng tới Google (không cần
secret), đổi mã và làm mới token đi qua Worker bằng JSON:

```java
public static final String DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code";
public static final String WORKER_BASE = "https://karaoke-auth.tracthong2001.workers.dev";
public static final String WORKER_EXCHANGE_URL = WORKER_BASE + "/exchange";
public static final String WORKER_REFRESH_URL = WORKER_BASE + "/refresh";

/** Body đổi mã: chỉ {"device_code": ...} — Worker tự thêm client_id +
 *  client_secret + grant_type ở phía server. */
public static String exchangeRequestBody(String deviceCode) {
    return new JSONObject().put("device_code", deviceCode == null ? "" : deviceCode).toString();
}

/** Body làm mới token: chỉ {"refresh_token": ...}. */
public static String refreshRequestBody(String refreshToken) {
    return new JSONObject().put("refresh_token", refreshToken == null ? "" : refreshToken).toString();
}
```

### 5.5. Relay Cloudflare — `worker/karaoke-auth.js` (toàn bộ file)

```javascript
const CLIENT_ID = '356196218257-ibrhnp7e1c93l641g6g0um3h0ncdrgdr.apps.googleusercontent.com';
const TOKEN_URL = 'https://oauth2.googleapis.com/token';

async function googleToken(params) {
  const body = new URLSearchParams(params);
  const r = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body,
  });
  const text = await r.text();
  return new Response(text, {
    status: r.status,
    headers: { 'Content-Type': 'application/json' },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === 'GET' && (url.pathname === '/' || url.pathname === '/health')) {
      return new Response(JSON.stringify({
        ok: true,
        service: 'karaoke-auth',
        secret_configured: Boolean(env.GOOGLE_CLIENT_SECRET),
      }), { headers: { 'Content-Type': 'application/json' } });
    }
    if (request.method !== 'POST') {
      return new Response(JSON.stringify({ error: 'method_not_allowed' }), { status: 405 });
    }
    let data = {};
    try { data = await request.json(); }
    catch { return new Response(JSON.stringify({ error: 'invalid_request' }), { status: 400 }); }
    if (!env.GOOGLE_CLIENT_SECRET) {
      return new Response(JSON.stringify({ error: 'server_error',
        error_description: 'client secret not configured' }), { status: 500 });
    }
    if (url.pathname === '/exchange') {
      if (!data.device_code) return new Response(JSON.stringify(
        { error: 'invalid_request', error_description: 'missing device_code' }), { status: 400 });
      return googleToken({
        client_id: CLIENT_ID,
        client_secret: env.GOOGLE_CLIENT_SECRET,
        device_code: data.device_code,
        grant_type: 'urn:ietf:params:oauth:grant-type:device_code',
      });
    }
    if (url.pathname === '/refresh') {
      if (!data.refresh_token) return new Response(JSON.stringify(
        { error: 'invalid_request', error_description: 'missing refresh_token' }), { status: 400 });
      return googleToken({
        client_id: CLIENT_ID,
        client_secret: env.GOOGLE_CLIENT_SECRET,
        refresh_token: data.refresh_token,
        grant_type: 'refresh_token',
      });
    }
    return new Response(JSON.stringify({ error: 'not_found' }), { status: 404 });
  },
};
```

Secret chỉ nằm trong biến mã hóa `GOOGLE_CLIENT_SECRET` của Worker — không có
trong file này, không có trong app, không có trong repo, không có trong chat.
