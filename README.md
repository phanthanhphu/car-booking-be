# Youngone Car Booking System — Backend

Spring Boot 3.3.5 / Java 17+ / Spring Security + JWT / MongoDB / SMTP outbox.
Chuyển đổi từ Booking Room; giữ lại xác thực Domain/System, quản lý User, mã hóa mật khẩu SMTP, Email Sender Management, outbox, retry và lịch sử email.

**IntelliJ:** xem `README_INTELLIJ.md`; root Gradle `carbooking-backend`; main class `org.bsl.carbooking.CarBookingApplication`.

## Chạy Gradle trong IntelliJ / Windows (không cần Docker)

Yêu cầu: JDK 17+, MongoDB đang chạy và tài khoản MongoDB có quyền tạo collection.
Khi chạy **Gradle `bootRun`**, Car Booking kết nối database mặc định **`car_booking`**,
chủ động tạo collections `users`, `car_bookings`, `car_vehicles`, `car_drivers`, `car_booking_history`
trên MongoDB; chỉ tạo index cho dữ liệu xe, tài xế, người dùng và mail đang dùng,
không tự tạo collection phòng họp cũ. Nếu DB mới chưa có user, ứng dụng cần mật khẩu bootstrap Admin mạnh.

Trong **PowerShell** (đổi URI nếu MongoDB ở máy chủ khác):

```powershell
$env:MONGODB_URI="mongodb://localhost:27017"
$env:MONGODB_DATABASE="car_booking"
$env:APP_BOOTSTRAP_ADMIN_PASSWORD="CHANGE-TO-YOUR-OWN-STRONG-PASSWORD"
$env:MAIL_APP_URL="http://10.232.100.69:3005"
.\gradlew.bat bootRun
```

Nếu dùng **nút Run Gradle trong IntelliJ**, biến môi trường đặt trong cấu hình chạy `CarBooking Backend`
(hoặc đặt trong hệ thống trước khi mở IntelliJ), không chỉ trong PowerShell riêng lẻ.
Run/Debug Configurations -> Gradle -> `CarBooking Backend` -> Environment variables:
`MONGODB_URI=mongodb://localhost:27017;MONGODB_DATABASE=car_booking;APP_BOOTSTRAP_ADMIN_PASSWORD=<your-secret>`.
Nếu MongoDB ở server `10.232.100.69`, sửa `MONGODB_URI` thành `mongodb://10.232.100.69:27017`
**chỉ khi** MongoDB thực sự lắng nghe ở địa chỉ/cổng đó và được phép truy cập.

Nếu MongoDB có xác thực, đặt đúng credentials trong URI bằng biến môi trường riêng tư
(không commit mật khẩu vào source). Không dùng tên `meeting_room_booking` nữa nếu muốn DB Car Booking độc lập.
Khi log hiển thị `Car Booking MongoDB database ready: car_booking`, Refresh MongoDB Compass.

**Lưu ý:** DB `car_booking` mới không chứa tài khoản, mật khẩu SMTP, lịch sử của Booking Room;
không tự động sao chép dữ liệu cũ. Để đăng nhập tài khoản Admin mới cần đặt
`APP_BOOTSTRAP_ADMIN_PASSWORD` ở lần chạy đầu (không có mật khẩu mặc định yếu).
Mỗi lần khởi động tiếp theo không ghi đè tài khoản đã có. Nếu muốn dùng DB cũ để thử nghiệm,
chủ động đặt `MONGODB_DATABASE=meeting_room_booking` sau khi sao lưu DB đó.

BE mặc định dùng port **8085**; FE: `http://10.232.100.69:3005`.

### Cấu hình email

Trong FE đăng nhập ADMIN → **Email Management**:

1. Nhập/cập nhật SMTP sender, mật khẩu SMTP và chọn **Default Sender**.
2. Cấu hình **Website URL** cho email deep link đến FE.
3. Bật **Outgoing Email Service**.
4. Thử **Test SMTP** và **Send Test Email**, kiểm tra `Mail Delivery History` đến `SENT`.

Nếu đã có sender từ dự án cũ, cần dùng lại khóa mã hóa `MAIL_CREDENTIALS_KEY` (hoặc file key đã được tạo trên máy chạy cũ), nếu không sẽ không giải mã được mật khẩu SMTP. Không lưu mật khẩu vào source hoặc README.

> Email là **outbox queue**, không gửi đồng bộ trong request. Khi chưa bật SMTP hoặc sender chưa hợp lệ, nghiệp vụ vẫn lưu request nhưng **không có email được gửi**. Cần theo dõi log và trạng thái trong Email Management.

## Luồng nghiệp vụ

1. Requester nhập `managerEmail`, pickup/return, nơi đón, điểm đến, mục đích, số người. Hệ thống xác minh Manager có tài khoản đang hoạt động với quyền `ROOM_MANAGER` hoặc `ADMIN`.
2. Gửi thông báo + email đến Manager và email xác nhận cho Requester. Trạng thái `PENDING_APPROVAL`.
3. Chỉ đúng người có **email tài khoản trùng `managerEmail`** được Approve / Reject; Reject bắt buộc lý do.
4. Approve chuyển sang `APPROVED`; gửi mail đến Requester, Admin Team.
5. Admin kiểm tra xe/tài xế đang hoạt động, đủ chỗ, không bị trùng thời gian; `ASSIGNED` và gửi email xác nhận.
6. Khi thiếu nguồn lực, Admin chuyển `PENDING_ASSIGNMENT`, ghi lý do/thời hạn trả lời, có thể đề xuất giờ khác. Requester chấp nhận thì yêu cầu về `APPROVED` để Admin phân lại; từ chối thì Admin tìm phương án khác.
7. Không có giải pháp: `UNABLE_TO_ASSIGN` và email lý do kết thúc.
8. Admin bấm `Start Trip` (tùy chọn) rồi `End Trip`; chuyển `COMPLETED`, giải phóng xe/tài xế cho lịch khác và gửi email.
9. Requester/Admin có thể hủy trước khi bắt đầu chuyến; lịch sử luôn được giữ lại.

Các hành động tạo bản ghi trong `car_booking_history` và những hành động chính tạo notification trong app.

## API (JWT authentication required)

- `POST /api/car-bookings` — Create request
- `GET /api/car-bookings/mine` — My requests
- `GET /api/car-bookings/manager` — Requests assigned to this Manager's email
- `GET /api/car-bookings/admin` — All requests, Admin only
- `GET /api/car-bookings/{id}` — Detail, owner/manager/admin only
- `GET /api/car-bookings/{id}/history` — History, same authorization
- `PATCH /api/car-bookings/{id}/approve`, `/reject` — Designated Manager only
- `PATCH /api/car-bookings/{id}/assign`, `/pending`, `/unable`, `/start`, `/finish` — Admin only
- `PATCH /api/car-bookings/{id}/accept-proposal`, `/decline-proposal` — Requester only
- `PATCH /api/car-bookings/{id}/cancel` — Requester or Admin
- `GET /api/car-resources/vehicles`, `/drivers` — Admin only
- `POST`, `PUT /{id}`, `DELETE /{id}` for `/api/car-resources/vehicles`, `/drivers` — Admin only
- Reuse `/api/auth/*`, `/api/admin/users/*`, `/api/admin/mail/*`, `/api/notifications/*`.

## Database & chuyển dữ liệu

- Collections mới: `car_bookings`, `car_booking_history`, `car_vehicles`, `car_drivers`.
- Collections được giữ từ Room Booking: `users`, `mail_settings`, `mail_sender_identities`, `mail_outbox`, `notifications`, v.v.
- Không chuyển yêu cầu đặt phòng họp thành yêu cầu đặt xe. Bộ khởi tạo không còn thêm phòng họp mẫu. Các Room Booking controller/job cũ **không được bật mặc định** (`@Profile("legacy-room")`).
- Không xóa bất cứ collection cũ nào khi ứng dụng chạy.
- Dùng cùng DB khi cần giữ cấu hình; nếu dùng DB mới, tài khoản và SMTP cần cấu hình lại.

## Kiểm thử và lưu ý vận hành

Kiểm tra code FE/BE bằng cú pháp tĩnh trong môi trường tạo gói; chưa chạy được full Gradle build hoặc SMTP/MongoDB integration test do máy tạo gói không tải được bản Gradle và dependencies. Trên máy triển khai, chạy:

```powershell
.\gradlew.bat clean test
.\gradlew.bat bootRun
```

Các ca thử ưu tiên: manager không trùng email bị từ chối; Manager từ chối có lý do; phân công xe/tài xế trùng giờ bị chặn; Pending/đề xuất giờ mới; End Trip giải phóng; SMTP test và `SENT`.

**Giới hạn quan trọng:** kiểm tra tránh trùng lịch hiện được khóa trong một JVM (`synchronized`) và kiểm tra lại tại BE; nếu triển khai **nhiều BE instances**, cần bổ sung distributed locking/atomic reservation trước khi vận hành. Các dữ liệu thời gian sử dụng múi giờ `Asia/Ho_Chi_Minh` theo cấu hình server.
