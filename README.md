# Vô Úy Android Hybrid App (`vn.io.vouy.app`)

Ứng dụng lai Android (Native Kotlin Shell + Chromium WebView + Jetpack Media3 + WorkManager + Offline Mirror) cho hệ sinh thái **Vô Úy Blog** (`https://vouy.io.vn`).

## Tính năng chính
- **Hiển thị Trang Chủ ngoại tuyến (`index.html`)**: Tự động đồng bộ bản snapshot mới nhất cùng bộ CSS/Icon/Lịch Âm nội bộ (1.5 MB), hiển thị đẹp ngay cả khi bật chế độ máy bay.
- **Nghe Pháp Thoại chạy nền (Jetpack Media3 ExoPlayer)**: Chạy ổn định khi tắt màn hình, điều khiển khóa màn hình/tai nghe Bluetooth, tự nhớ vị trí nghe dở, Hẹn giờ tắt (fade-out), chỉnh tốc độ 0.75x–2.0x.
- **Kho Quản Lý Pháp Thoại Đã Tải Về**: Tải nền có thanh tiến trình (WorkManager), tìm kiếm, lọc chuyên mục, phát ngoại tuyến tự động, xuất bản sao ra `Music/VoUy`, chia sẻ MP3, quản lý dung lượng.
- **Biên tập Media Studio ổn định**: Hỗ trợ chọn đa tệp (`.srt`, `.vtt`, audio, video, PDF) và xuất file `blob:` dung lượng lớn theo từng mảnh 512KB thẳng vào bộ nhớ máy qua MediaStore.
- **Thông báo**: Nhắc Mùng 1, Rằm, Lễ Phật LPĐSHV offline + hỗ trợ Firebase Cloud Messaging (FCM) dùng chung dự án `gemini-key-manager`.
- **Giữ nguyên 100% bảo mật 4 lớp**: Không đóng gói 25 công cụ quản trị/nội bộ vào APK; giữ nguyên Netlify Edge `protect-tools.js` + HttpOnly Cookie + `auth-guard.js`.

## Cấu hình GitHub Secrets (Tùy chọn)
- `GOOGLE_SERVICES_JSON`: Nội dung file `google-services.json` (tải từ Firebase `gemini-key-manager` cho app Android `vn.io.vouy.app`) được mã hóa Base64 để kích hoạt FCM Push Notification.
- `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`: Keystore ký số phát hành cố định (nếu chưa cấu hình, GitHub Actions tự tạo keystore ký bản Release APK để cài trực tiếp).
