# Gaming EQ — tích hợp vào trang Âm thanh (StretchX 3.0.0)

Profile EQ 10 băng **riêng cho từng game**, theo cơ chế firmware REDMAGIC Nova (bảng `equalizer_params`). Nằm trong thẻ **“Gaming EQ · theo từng game”** của Audio Studio; dùng lại GlowCard / Ui.choice / EqBandView / ExpandablePanel / Haptics.
Thẻ “EQ xem trước chung” cũ được giữ nguyên chức năng (chỉ đổi tiêu đề để không nhầm với profile theo game). Không liên quan tới profile âm thanh Normal/Game/Music/Movie của thiết bị.

## File
| File | Vai trò |
|---|---|
| `audio/GameEq.kt` | `GameEqCodec` (chuỗi `a_b_..._j`, tương đương `readEqGain`/`getEqGainStr`), `GameEqDefaults` (GUN_FIGHT_PKGS, Gun/Foot, mẫu), `GameEqStore` (SharedPreferences riêng `stretchx_gameeq`; trường theo firmware: `eq_plan_name`, `eqgain`, `eq_select`, `unique_id`, `eq_use_time`, `plan_update_time`) |
| `audio/GameEqStudio.kt` | Trạng thái duy nhất + luồng: đổi game, throttle 200 ms khi kéo, commit khi thả, lưu đủ 10 băng, áp dụng + đọc lại + timeout |
| `audio/GameEqTracker.kt` | Nhận diện foreground: dùng lại lệnh `dumpsys … ResumedActivity` qua Shizuku như `SessionService`; `ContentObserver` trên `Settings.Global["nubia_game_mode"]` chỉ để đọc ngay |
| `audio/GeqProbe.kt` | Thăm dò GEQ chỉ-đọc bằng reflection (không khởi tạo effect, không gọi hàm) |
| `audio/AudioStudio.kt` | +2 dòng: `notifyChanged()` và gọi `GameEqStudio.onVisible()` trong `visible()` |
| `audio/AudioPage.kt` | Thẻ Gaming EQ + hộp thoại tạo/đổi tên/xóa profile |

## Quy tắc
* Mỗi game một bộ profile; game chưa có -> “Mặc định” 0 dB. Chỉ 6 package GUN_FIGHT có thêm “Gun”/“Foot” (vẫn chọn “Mặc định” trước, không ép preset FPS).
* Đổi game: hủy lệnh đang chờ, nạp profile của game mới, gain game cũ không ở lại. Không đọc được package -> không đổi profile. Rời game ~6 giây -> trạng thái “không có game”.
* Theo dõi game **chỉ chạy** khi trang Âm thanh đang mở hoặc có phiên game của StretchX; ngoài ra dừng hẳn.

## DTS GEQ — chưa xác minh
`EqResolver` vẫn trả **Preview**; thẻ hiển thị `PREVIEW ONLY` hoặc `UNAVAILABLE`. “Đã áp dụng” chỉ xuất hiện khi có `EqBackend` thật **và** đọc lại khớp đủ 10 băng. DTS ON/OFF không bị thay đổi.
