# Gyro Lab (StretchX 3.0.0)

Module đo, ghi và phân tích **gyroscope** trực tiếp từ `SensorManager`. Là nền tảng cho Sensitivity Finder (VALORANT Mobile) sau này.
Không root, không Shizuku, không quyền lưu trữ. Giao diện Classic Views, dùng lại GlowCard / ActionButton / ExpandablePanel / LiquidBar.

> **Trạng thái xác minh:** mã chưa được build hay chạy trên REDMAGIC Nova trong phiên phát triển này (không có Kotlin/Gradle/thiết bị).
> Mọi mục "Cần kiểm tra trên máy thật" ở cuối là chưa xác minh. Build bằng GitHub Actions hiện có.

## Dùng thế nào
1. Mở tab **Gyro Lab** (mục cuối trong điều hướng; cũng tìm được bằng Command Palette).
2. **Live**: khi trang hiển thị, cảm biến tự chạy; biểu đồ X/Y/Z 5 giây, 4 ô giá trị, accuracy.
3. **Tốc độ yêu cầu**: *Game (~50 Hz)*, *200 Hz* (mặc định), *Tối đa* (> 200 Hz, dùng quyền `HIGH_SAMPLING_RATE_SENSORS`, cấp tự động; thiếu thì hạ về 200 Hz và báo). **Tốc độ thực luôn được đo từ timestamp**, hiển thị ở *Sensor Statistics*.
4. **Calibration**: đặt máy yên trên mặt phẳng → chọn 30/45/60 s → *Bắt đầu*. Ổn định ⇒ lưu + áp dụng; không ổn định ⇒ **không áp dụng**, liệt kê lý do kèm số đo. Calibration lại bất cứ lúc nào; *Xóa calibration* để bỏ.
5. **Ghi CSV**: *Start* → *Stop* → *Export CSV* (chọn nơi lưu bằng Storage Access Framework). File tạm nằm trong cache của app. CSV luôn là **dữ liệu thô** (chưa trừ bias).
6. *Reset Statistics* xoá thống kê và tích phân góc (không ảnh hưởng bản ghi).
7. Ra nền (Home / đổi app) ⇒ tự dừng ghi và calibration, hủy listener cảm biến (Android 9+ không giao sự kiện cảm biến liên tục cho app nền).

## CSV
```
timestamp_ns,elapsed_ms,x_rad_s,y_rad_s,z_rad_s,accuracy
```
`timestamp_ns` = `SensorEvent.timestamp` (nano giây, cùng gốc `elapsedRealtimeNanos`); `elapsed_ms` tính từ mẫu đầu (độ chính xác µs). Không dùng `System.currentTimeMillis()` cho khoảng cách mẫu.
Ghi trên luồng riêng qua hàng đợi (tối đa 500 000 mẫu); mẫu tràn (nếu có) được **đếm và báo**, không bỏ âm thầm. Giới hạn 150 MB/bản ghi (tự dừng và báo).

## Kiến trúc (`app/.../gyro/`)
| File | Vai trò |
|---|---|
| `GyroSensorManager` | Bọc `SensorManager`; HandlerThread riêng; chỉ giữ `applicationContext`; đọc thông tin cảm biến tại runtime; hạ tốc độ nếu `SecurityException` |
| `GyroLab` | Bộ điều khiển (singleton): vòng đời cảm biến, ghi, calibration, bộ đệm vòng cho biểu đồ, hồ sơ; UI chỉ đọc ảnh chụp theo nhịp 40 ms |
| `GyroAnalysisEngine` | **Không phụ thuộc UI.** `RunningStat` (Welford), `GyroAccumulator` (mean/std/min/max/RMS/peak, Δt: mean/std/p50/p95/p99 + histogram, tích phân góc), đánh giá ổn định |
| `GyroCalibration` | Máy trạng thái thu 30–60 s; tiến độ theo timestamp thật; kết quả + lý do |
| `GyroRecorder` | Ghi CSV nền, hàng đợi, đóng file an toàn |
| `GyroCsvExporter` | Xuất qua `ACTION_CREATE_DOCUMENT` (SAF), sao chép nền |
| `GyroData` / `GyroPrefs` | Kiểu dữ liệu; lưu riêng `stretchx_gyro` (không đụng `Prefs`) |
| `GyroChartView` | Biểu đồ thời gian thực, không nội suy |
| `GyroLabPage` | Giao diện 6 card |

Sửa file có sẵn (tối thiểu): `MainActivity.kt` (thêm tab + vòng đời + `onActivityResult`), `NavigationMotion.kt` (nhãn nhỏ hơn khi ≥ 7 mục), `FeedbackMotion.kt` (thêm `ActionButton.abort` để huỷ thao tác chưa có kết quả), `AndroidManifest.xml`.
Không sửa Engine, Sf, Touch, Shizu, Stretch, Profiles, Prefs, Tile, Audio, Network.

## Bias / Noise / Drift
- **Bias**: mean khi đứng yên (độ lệch trung bình) — *không phải* độ nghiêng thiết bị.
- **Noise**: std (dao động ngẫu nhiên). **Drift**: sai số cộng dồn khi tích phân ω.
- Tích phân `angle += ω × Δt` (Δt từ timestamp; bỏ qua khoảng đứt > 0,25 s). Là **ước lượng**, không phải góc tuyệt đối.
- `TYPE_GYROSCOPE` thường đã được HAL bù bias/nhiệt độ ⇒ mean khi đứng yên thường nhỏ nhưng không chắc bằng 0; bias đổi theo nhiệt độ.

### Ngưỡng "ổn định" (tham số phân tích, không phải thông số cảm biến)
std mỗi trục ≤ 0,004 rad/s · |mean nửa đầu − nửa sau| ≤ 0,002 rad/s · tốc độ góc đỉnh ≤ 0,05 rad/s · đủ ≥ 90 % thời lượng · tốc độ thực ≥ 20 Hz · không đứt mẫu.
Hằng số nằm trong `GyroAnalysisEngine`; có thể chỉnh sau khi có số đo thật của LSM6DSO.

## Sensitivity Finder (chưa triển khai suy luận)
Chỉ chuẩn bị cấu trúc: **Device Profile** (tự thu thập), **Player Profile** (chưa có dữ liệu), **Game Profile** (do người dùng nhập; không tính toán). **Không suy ra sensitivity chỉ từ cảm biến**: cần bước hiệu chuẩn đối chiếu chuyển động thiết bị với góc xoay camera trong game do người dùng tự ghi. Không can thiệp bộ nhớ game, không inject, không điều khiển game.

## Manifest
- `HIGH_SAMPLING_RATE_SENSORS` (quyền thường, không hỏi người dùng) — chỉ cần cho tốc độ "Tối đa".
- `uses-feature android.hardware.sensor.gyroscope required="false"` — vẫn cài được trên máy không có gyroscope (trang báo "không có gyroscope").

## Cần kiểm tra trên máy thật (chưa xác minh)
1. Build thành công (Debug + Release) — chưa có kết quả build thực tế.
2. Tên cảm biến hiển thị đúng (kỳ vọng LSM6DSO theo DevCheck), resolution/range/minDelay/reporting mode.
3. Tốc độ thực ở 3 chế độ; có vượt 200 Hz ở "Tối đa" không; jitter (std Δt, p99).
4. Calibration 30/45/60 s: mean/std khi đặt yên; ngưỡng ổn định có hợp lý với máy này không.
5. Ghi CSV vài phút ở 200 Hz và "Tối đa": số mẫu = số mẫu hiển thị, `dropped = 0`, file mở được; xuất SAF ra bộ nhớ trong/Drive.
6. Xoay màn hình / đổi tab / ra nền khi đang ghi hoặc calibration; không rò listener (cảm biến tắt khi rời trang).
7. Thanh điều hướng dưới (điện thoại) với 7 mục; sidebar tablet.
8. Các tab cũ (Âm thanh, Kéo dãn, Game, …) hoạt động như trước.
