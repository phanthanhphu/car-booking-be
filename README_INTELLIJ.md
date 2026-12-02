# Car Booking Backend — IntelliJ IDEA

1. Open the `carbooking_be` folder as a **Gradle project** (do not open the old Meeting Room project).
2. Ensure Gradle JVM / Project SDK uses **JDK 17**.
3. Click **Reload All Gradle Projects** on the Gradle tool window. The project should display `carbooking-backend`.
4. Use provided **CarBooking Backend** Gradle run configuration (runs `bootRun`), or execute `./gradlew.bat bootRun` in IntelliJ Terminal.
5. For a manual **Application** configuration, use:
   - Main class: `org.bsl.carbooking.CarBookingApplication`
   - Module / classpath: `carbooking-backend.main`
   - Working directory: current `carbooking_be` project root
6. If the old module label persists on your machine, close the old project, reopen the updated folder as a Gradle project, and refresh Gradle. Your local `.idea` can retain old project metadata. Do not delete `.idea` without checking whether you have custom run configurations.

**Mặc định từ bản này:** chạy Gradle `bootRun` sẽ dùng database MongoDB `car_booking` và tự tạo các collection Car Booking. Với DB mới, đặt `APP_BOOTSTRAP_ADMIN_PASSWORD` và `MONGODB_URI` phù hợp trong Run Configuration. Không cần Docker để khởi tạo database.

**Compatibility:** `ROOM_MANAGER` vẫn là giá trị role để đảm bảo tương thích nghiệp vụ và mã hóa SMTP vẫn có thể sử dụng đường dẫn cũ `.meeting-room-booking`. DB mới không tự có user hoặc SMTP của hệ thống cũ.
