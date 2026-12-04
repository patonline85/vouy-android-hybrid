<div align="center">

# Vô Úy Blog — Ứng Dụng Android (Hybrid App)

**"Kết nối và chia sẻ hành trình học Phật"**

[![Website](https://img.shields.io/badge/Website-vouy.io.vn-8B5A2B?style=flat-square&logo=google-chrome&logoColor=white)](https://vouy.io.vn/)
[![Platform](https://img.shields.io/badge/Nền_tảng-Android-3DDC84?style=flat-square&logo=android&logoColor=white)]()
[![Package](https://img.shields.io/badge/Package-vn.io.vouy.app-5C7AEA?style=flat-square)]()
[![Community](https://img.shields.io/badge/Cộng_đồng-Hoàn_toàn_miễn_phí-D4AF37?style=flat-square)]()

*Phương tiện nhỏ bé, phi lợi nhuận — nguyện làm người bạn đồng hành cùng quý đạo hữu trên bước đường tu học, lắng nghe Chánh Pháp và giữ gìn chánh niệm mỗi ngày.*

</div>

---

## 🙏 Duyên Khởi

Kính chào quý liên hữu, quý Phật tử và các bạn yêu mến Phật pháp,

**Vô Úy Android Hybrid App** (`vn.io.vouy.app`) được xây dựng với tâm nguyện giản dị: mang hệ sinh thái [**Vô Úy Blog**](https://vouy.io.vn/) — nơi chia sẻ bài viết Phật học, kho Pháp thoại, tiện ích niệm Kinh, Kinh văn và Lịch Âm lễ Phật — đến gần hơn với mọi người ngay trên chiếc điện thoại Android.

Dự án hoàn toàn **miễn phí và phục vụ cộng đồng**. Nhóm thực hiện chỉ mong góp một chút công sức nhỏ mọn làm phương tiện thiện xảo, giúp việc nghe Pháp, đọc Kinh và theo dõi ngày lễ Phật trở nên thuận tiện, nhẹ nhàng và ít bị gián đoạn nhất, ngay cả khi không có kết nối mạng.

---

## ☸️ Kiến Trúc Ứng Dụng

Ứng dụng được phát triển theo mô hình lai (**Android Hybrid App**), kết hợp sự gọn nhẹ của nền tảng web với độ ổn định của công nghệ gốc trên Android:

* **Nền tảng lõi:** Native Kotlin Shell + Chromium WebView
* **Âm thanh & Pháp thoại:** Jetpack Media3 (ExoPlayer)
* **Tác vụ nền:** Android WorkManager
* **Lưu trữ ngoại tuyến:** Cơ chế đồng bộ Offline Mirror

---

## 🌸 Các Tính Năng Chính

### 1. Trang Chủ Ngoại Tuyến — Tĩnh Lặng Không Lo Mất Kết Nối
* Tự động đồng bộ bản sao mới nhất của Trang Chủ (`index.html`) cùng trọn bộ giao diện (CSS, Icon) và dữ liệu Lịch Âm nội bộ với dung lượng rất gọn nhẹ (**~1.5 MB**).
* Hiển thị trang nhã, mượt mà ngay cả khi thiết bị ở nơi không có sóng hoặc bật chế độ máy bay để giữ sự yên tĩnh trong giờ công phu.

### 2. Nghe Pháp Thoại Chạy Nền (Jetpack Media3 ExoPlayer)
* Phát âm thanh ổn định ngay cả khi tắt màn hình, giúp tiết kiệm pin và thuận tiện lắng nghe trong lúc nghỉ ngơi hay di chuyển.
* Hỗ trợ điều khiển trực tiếp từ **màn hình khóa** và **tai nghe Bluetooth**.
* **Tự động ghi nhớ vị trí nghe dở** để quý đạo hữu dễ dàng tiếp nối bài Pháp còn dang dở.
* Tích hợp **Hẹn giờ tắt êm dịu (fade-out)** và tùy chỉnh tốc độ nghe linh hoạt từ **0.75x đến 2.0x**.

### 3. Kho Quản Lý Pháp Thoại Đã Tải Về
* Tải Pháp thoại chạy nền có hiển thị thanh tiến trình rõ ràng thông qua **WorkManager**.
* Dễ dàng tìm kiếm, lọc theo chuyên mục và tự động ưu tiên phát ngoại tuyến khi không có mạng.
* Hỗ trợ xuất bản sao lưu sang thư mục `Music/VoUy`, chia sẻ tệp `.mp3` để gieo duyên Pháp bảo đến người thân, và quản lý dung lượng bộ nhớ thuận tiện.

### 4. Hỗ Trợ Biên Tập Media Studio Ổn Định
* Phục vụ công tác hoằng pháp và biên tập tài liệu: hỗ trợ chọn nhiều tệp cùng lúc (`.srt`, `.vtt`, âm thanh, video, PDF).
* Cơ chế xuất tệp `blob:` dung lượng lớn theo từng mảnh **512KB** trực tiếp vào bộ nhớ thiết bị thông qua **MediaStore**, hạn chế tối đa tình trạng tràn bộ nhớ.

### 5. Nhắc Nhở Ngày Trai & Lễ Phật
* Tự động nhắc nhở ngày **Mùng 1**, ngày **Rằm**, và các ngày **Lễ Phật Đại Sám Hối Văn (LPĐSHV)** hoàn toàn ngoại tuyến.
* Hỗ trợ nhận thông báo đẩy qua **Firebase Cloud Messaging (FCM)** dùng chung hạ tầng dự án `gemini-key-manager`.

### 6. Giữ Vững 4 Lớp Bảo Mật Nguyên Bản
* **Tuyệt đối không đóng gói** 25 công cụ quản trị và nội bộ (Phòng Quản Trị, Phòng Hoằng Pháp, Phòng Tiện Ích nội bộ) vào tệp cài đặt APK.
* Bảo toàn 100% hệ thống bảo vệ từ nền tảng gốc: **Netlify Edge (`protect-tools.js`)**, **HttpOnly Cookie** và **`auth-guard.js`**.

---

## ⚙️ Cấu Hình GitHub Secrets (Tùy Chọn)

Dành cho quý đạo hữu hoặc các bạn kỹ thuật muốn tự biên dịch (build) và phát hành ứng dụng thông qua **GitHub Actions**:

| Tên Secret | Mục đích & Ghi chú |
| :--- | :--- |
| `GOOGLE_SERVICES_JSON` | Nội dung tệp `google-services.json` (tải từ Firebase `gemini-key-manager` cho ứng dụng Android `vn.io.vouy.app`), mã hóa dưới dạng **Base64** để kích hoạt thông báo đẩy FCM. |
| `KEYSTORE_BASE64` | Tệp Keystore ký số phát hành cố định (mã hóa **Base64**). |
| `KEYSTORE_PASSWORD` | Mật khẩu mở khóa Keystore. |
| `KEY_ALIAS` | Tên bí danh (alias) của khóa ký số. |
| `KEY_PASSWORD` | Mật khẩu của khóa ký số. |

> **Lưu ý nhẹ nhàng:** Nếu các biến Keystore chưa được thiết lập, quy trình GitHub Actions sẽ tự động khởi tạo một Keystore để ký bản **Release APK**, giúp việc cài đặt và trải nghiệm trực tiếp diễn ra thuận lợi.

---

## 🤝 Chung Tay & Đóng Góp

Với hiểu biết và khả năng còn nhiều hạn chế, ứng dụng chắc chắn không tránh khỏi những thiếu sót trong quá trình vận hành. Chúng tôi luôn thành tâm lắng nghe và biết ơn mọi ý kiến đóng góp từ quý đạo hữu:

* **Báo lỗi hoặc góp ý tính năng:** Xin hoan hỷ mở một *Issue* mới ngay trên kho lưu trữ này.
* **Đồng hành phát triển:** Mọi đóng góp mã nguồn (*Pull Request*) trên tinh thần thiện chí và phụng sự cộng đồng đều vô cùng trân quý.
* **Kết nối cùng hệ sinh thái:** Ghé thăm trang chủ tại [https://vouy.io.vn/](https://vouy.io.vn/) để cùng nhau học Phật.

---

<div align="center">

### 🪷 Lời Hồi Hướng

*Nguyện đem chút công đức nhỏ bé này hồi hướng đến khắp pháp giới chúng sanh.*  
*Kính chúc quý đạo hữu thân tâm thường an lạc, trí tuệ sáng suốt, luôn tinh tấn và vững chãi trên lộ trình tu học.*

**Nam Mô A Di Đà Phật** 🙏

</div>
