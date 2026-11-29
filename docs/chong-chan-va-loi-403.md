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
