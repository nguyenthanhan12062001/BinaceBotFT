# Lưu ý khi phát hành lên Google Play (`chuyphathanh.md`)

> Tài liệu này ghi nhận riêng các quy định của **Google Play Creator Program** và **Google Play Developer Program** để rà soát nếu sau này muốn đưa ứng dụng từ bản dùng cá nhân sang phát hành công khai.
> **Trạng thái hiện tại:** App dùng riêng tư cho cá nhân, chưa phát hành lên CH Play.

---

## 1. Hạn chế của Google Play Creator Program
- **Danh mục bị cấm (Prohibited Categories):**
  - Ứng dụng liên quan đến **Cryptocurrency & Blockchain** (ví crypto, sàn/giao dịch coin/token, NFT, mining) và **Regulated Trading** (giao dịch tài chính thực) **không được phép** phân phối trên Google Play Creator Program.
  - Vì app này giao dịch Binance Futures (kể cả Testnet/Live), app sẽ **không đủ điều kiện** tham gia Creator Program.
- **Đối tượng & nội dung:** 18+ only (không nhắm tới trẻ em / Designed for Families), giới hạn nội dung PG-13.
- **Quảng cáo & kiếm tiền:** Creator Program cấm hoàn toàn monetization bằng quảng cáo và các SDK quảng cáo (AdMob, Display Ads, Mediation, Instream Video Ads).
- **Quyền bị cấm tuyệt đối trên Creator Program:**
  - `BIND_ACCESSIBILITY_SERVICE`
  - `REQUEST_INSTALL_PACKAGES` / `PackageInstaller` / `ACTION_INSTALL_PACKAGE`
  - `BIND_NOTIFICATION_LISTENER_SERVICE`
  - SMS & Call Log (`READ_SMS`, `SEND_SMS`, `WRITE_SMS`, `RECEIVE_SMS`, `RECEIVE_WAP_PUSH`, `RECEIVE_MMS`, `READ_CALL_LOG`, `WRITE_CALL_LOG`, `PROCESS_OUTGOING_CALLS`)
  - Cần kiểm tra manifest sau khi merge thư viện bên thứ 3 để đảm bảo không vô tình kéo theo các quyền trên.

## 2. Quy định chung của Google Play Developer Program (nếu phát hành qua track khác)
- **Khai báo Foreground Service (`foregroundServiceType`):**
  - Với Android 14+ (targetSdk 34+), bắt buộc khai báo rõ `android:foregroundServiceType` phù hợp (ví dụ `dataSync` hoặc loại hợp lệ khác theo chính sách hiện hành) kèm quyền tương ứng (`FOREGROUND_SERVICE_*`) và giải trình khi submit lên Play Console.
- **Tối ưu pin (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`):**
  - Google Play hạn chế việc tự động xin quyền `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` nếu app không thuộc nhóm ngoại lệ. Nếu phát hành, nên chuyển sang hướng dẫn người dùng tự mở trang cài đặt pin của hệ thống thay vì xin quyền trực tiếp.
- **Quyền bộ nhớ & Xuất file CSV/Log:**
  - Không dùng `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`, `READ_MEDIA_IMAGES/VIDEO`.
  - Dùng **Storage Access Framework (`Intent.ACTION_CREATE_DOCUMENT`)** hoặc app-specific storage (`filesDir` / `getExternalFilesDir`) + share sheet để xuất CSV/log.
- **Chính sách tài chính & rủi ro người dùng:**
  - Cần bổ sung Privacy Policy, Data Safety form, disclaimer rủi ro giao dịch Futures/đòn bẩy, minh bạch cách lưu trữ API key (chỉ lưu local được mã hóa trên thiết bị, không gửi về server trung gian).
  - Một số quốc gia/khu vực có quy định pháp lý riêng với dịch vụ giao dịch tiền mã hóa & phái sinh.
- **Metadata & nhận diện thương hiệu:**
  - Tên app tối đa 30 ký tự, không emoji, không ALL CAPS, không từ quảng cáo ("Free", "Best", "#1").
  - Không giả mạo thương hiệu hoặc logo chính thức của **Binance** (ví dụ đặt tên riêng thay vì "Binance Bot Official").
- **Toàn vẹn hệ thống & SDK:**
  - Tuyệt đối không tải và thực thi mã động (`.dex`, `.jar`, `.so`).
  - Rà soát toàn bộ thư viện bên thứ 3 trước khi build bản release.

## 3. Checklist nhanh nếu quyết định phát hành sau này
- [ ] Xác định kênh phân phối phù hợp (không dùng Creator Program cho app crypto/trading).
- [ ] Kiểm tra tên app, icon, mô tả không vi phạm nhãn hiệu Binance và giới hạn 30 ký tự.
- [ ] Rà soát `AndroidManifest.xml` (quyền foreground service, battery optimization, không có quyền cấm).
- [ ] Chuyển toàn bộ xuất/nhập file sang SAF / app-specific storage.
- [ ] Bổ sung Privacy Policy, Data Safety và thông báo miễn trừ trách nhiệm tài chính.
- [ ] Tắt log nhạy cảm (tuyệt đối không log API Key/Secret, Telegram Token, chữ ký HMAC).
- [ ] Đổi sang release signing keystore riêng, bật R8/ProGuard và kiểm tra kỹ trên thiết bị thật.
