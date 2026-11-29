# Thiết bị: FPT Play 650 (box karaoke chính)

Ghi lại từ log thật trên box và từ thông số dòng máy, ngày 29/11/2026.
Dùng để build app cho đúng máy — sai chip là sai hết đường giải mã và ABI.

## Phần cứng

- **Máy:** FPT Play 650, hãng Innopia (SEI Robotics), Android TV 11, SDK 30.
- **Chip:** Amlogic — bằng chứng trên box: decoder
  `OMX.amlogic.vp9.decoder.awesome2`. Dòng 650 (2022) dùng **S905Y4**:
  4 nhân **ARM Cortex-A55**, GPU **Mali-G31 MP2**, RAM **2GB**.
  Chưa xác nhận từng chữ từ chính box (S905Y4 hay S905X4) — chạy app
  TvBoxInfo trên box, nó đọc thẳng `/proc/cpuinfo` là biết chắc.
- **ABI:** `armeabi-v7a` (32-bit). Chip vốn là ARM 64-bit nhưng hệ điều
  hành trên box chạy 32-bit, nên APK build 32-bit.
- **Mạng:** LAN 192.168.1.155. IP ra ngoài IPv6
  `2405:4803:e20c:27b0:840:28bc:69e0:641e` (FPT Telecom, Hà Nội), ổn định.
- **Root:** không (stock, chưa root).

## Trạng thái hiện tại (29/11/2026 23:02–23:32)

- App **v1.0.60 (vc61)**, bản mới nhất. Tunnel Pinggy online, WARP tắt,
  đã đăng nhập Google (tracthong009@gmail.com).
- **Box đang không phát gì, kẹt ở lỗi giải mã VP9** (log PLAY-ERR 23:02:55):
  2 video VP9 1080p lỗi liên tiếp, cả đường trực tiếp lẫn qua proxy đều lỗi
  `Decoder init failed: OMX.amlogic.vp9.decoder.awesome2 ...
  [IllegalArgumentException: The surface has been released]`.
  Sau 3 bài lỗi liên tiếp, app tự chờ 90 giây. Hàng chờ trống.
- **Không phải do chip yếu:** chip này giải mã VP9 4K60 bằng phần cứng,
  và log ghi `format_supported=YES` — lỗi là surface của video bị thả ra
  trước khi decoder khởi động, không phải chip không giải mã nổi.
- Đường đăng nhập vẫn 403 cả 3 client (web/tvhtml5/android), nhưng
  visionos resolve được bình thường (ip=v4) — lấy link vẫn ổn, hỏng ở
  khâu phát.
- Kênh log: webhook.site token `0ca641f6-...` (17/50 bản ghi lúc 23:32,
  hết hạn ~06/12/2026).

## Việc còn chờ

- Chạy TvBoxInfo trên box để xác nhận chính xác mã chip (S905Y4 hay
  S905X4), số nhân, xung, RAM thật — chụp màn hình gửi lại.
- Tìm nguyên nhân surface bị thả khi phát VP9 (xem mục "Video overlay"
  trong log: overlay tạo → hiện → ẩn ngay trước lúc decoder khởi động).
