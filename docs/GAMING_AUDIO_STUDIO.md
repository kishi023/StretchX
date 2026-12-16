# Gaming Audio Studio — tích hợp vào StretchX 3.0.0

Trang thứ 6 **“Âm thanh”** (cạnh Tổng quan · Kéo dãn · Game · Công cụ · Thiết bị). Không phải app riêng; dùng lại toàn bộ hệ thiết kế 2.9.0
(GlowCard, ActionButton, ExpandablePanel, PulseDot, SelectionMotion, Haptics, MotionPreferences, NavBar, ToastHost, token màu).

## Kiến trúc (package `com.vstretch.app.audio`)
| File | Vai trò |
|---|---|
| `AudioStudio.kt` | Nguồn trạng thái duy nhất (`AudioUiState`), refresh / điều khiển / EQ xem trước / preset / chẩn đoán |
| `DtsBroadcastClient.kt` | Gửi broadcast tường minh tới `com.dts.dtssdk.DtsBroadcastManager`; 1 receiver đếm tham chiếu, hàng đợi tuần tự, timeout |
| `DtsController.kt` | Giao thức mức cao: GET/SET/INFO, thử `requestId` dạng số rồi dạng chuỗi, parse `dtsState`, parse AudioFlinger |
| `AudioSystem.kt` | Kiểm tra chỉ-đọc bằng API công khai: package, receiver, quyền, `AudioEffect.queryEffects()`, route |
| `DtsEqualizer.kt` | Hằng số EQ (10 băng, −12…+12), `EqBackend` (cổng ghi EQ thật), `EqResolver` (thăm dò không tác dụng phụ) |
| `AudioPreset.kt`, `AudioPrefs.kt` | Preset dựng sẵn + preset người dùng lưu; SharedPreferences RIÊNG `stretchx_audio` (không đụng `Prefs`) |
| `AudioDiagnostics.kt` | 12 kiểm tra, mỗi mục phân loại VERIFIED / PARTIAL / BLOCKED / UNVERIFIED / UNSUPPORTED |
| `AudioPage.kt`, `EqViews.kt` | UI: 5 thẻ (Trạng thái, Điều khiển DTS, Equalizer, Presets, Tương thích) |

Tích hợp: `MainActivity` chỉ thêm `PageDef`, nhánh `fillPage`, 3 lệnh palette và 4 móc vòng đời; không đổi Engine/Stretch/Touch/Shizu/Game/Tile/Floating/Session/Profile.

## Ma trận API (trạng thái TRƯỚC khi chạy trên máy — app tự xác minh khi bấm “Chạy chẩn đoán”)
| API | Trạng thái ban đầu | Cách app chứng minh |
|---|---|---|
| Receiver `DtsBroadcastManager` tồn tại / exported | Đã xác nhận bằng Termux/ADB (UID khác) | `queryBroadcastReceivers` từ UID StretchX |
| Quyền `com.dts.permission.DTS_EFFECT` (normal) | Đã khai báo trong manifest | `checkSelfPermission` |
| `GET_DTS_STATE` → phản hồi | **UNVERIFIED** với app bên thứ ba | Nhận `GET_DTS_RESULT`; có `dtsState` mới tính VERIFIED |
| `GET_INFO` → `sdkVersion` | **UNVERIFIED** | Nhận `GET_SDK_INFO_RESULT` |
| `SET_DTS_ENABLED/DISABLED` | **UNVERIFIED** | Chỉ khi người dùng xác nhận: gửi → đọc lại → khớp mới VERIFIED; không đổi = READ_ONLY |
| Audio effect UUID `146edfc0-…` | Thấy trong AudioFlinger (dumpsys) | `AudioEffect.queryEffects()` (API công khai) |
| `DtsAudio` (reflection) | **UNVERIFIED / có thể bị hidden-API chặn** | Chỉ kiểm tra nạp lớp + constructor, KHÔNG khởi tạo |
| GEQ 10 băng (`DtsManager`) | **UNVERIFIED** | Thiếu tên lớp đầy đủ + ID tham số GEQ → EQ chỉ Preview |
| EqualizerSettingProvider / Service / gamefloat | **BLOCKED** (signature) | Không thử vượt bảo vệ |
| AudioFlinger “DTS Enabled” | Đọc được bằng Shizuku shell | Đối chiếu độc lập, KHÔNG dùng để kết luận quyền của StretchX |

## Quy tắc “không trạng thái giả”
* Thành công chỉ được báo sau khi **đọc lại** khớp. Gửi broadcast xong ≠ thành công.
* Không có backend EQ đạt chuẩn ⇒ **không có nút Apply**; EQ/preset gắn nhãn *PREVIEW ONLY*, thông báo rõ “chưa áp dụng vào DTS”.
* Preset phân biệt: *đã lưu* · *đang xem trước* · *đã áp dụng* (chỉ có khi backend được xác minh — hiện chưa có).

## Quy trình kiểm chứng trên REDMAGIC Nova (bạn thực hiện)
1. Cài APK 3.0.0, mở trang **Âm thanh** → thẻ Trạng thái tự đọc DTS.
2. **Chạy chẩn đoán** → xem bảng; **Sao chép báo cáo** (CHI TIẾT NÂNG CAO) và gửi lại để hoàn thiện EQ.
3. Bật/tắt DTS bằng công tắc (có hộp thoại xác nhận) → kiểm tra kết luận Điều khiển: Đã xác minh / Read-only.
4. Kiểm tra các trang cũ (Kéo dãn, Game, Công cụ, Thiết bị), cửa sổ nổi, Quick Settings tiles, xoay màn hình, Reduce Motion.

## Việc còn lại để EQ thật hoạt động
Cần một trong hai (do không được vượt bảo vệ hệ thống): (a) tên lớp đầy đủ + ID tham số GEQ của `DtsAudio`/`DtsManager` kèm bằng chứng gọi được từ app bên thứ ba;
(b) báo cáo chẩn đoán cho thấy phương án hợp lệ khác. Khi có, chỉ cần cài đặt `EqBackend` và `EqResolver` trả `EqAvailability.Live`.
