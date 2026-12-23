# Ứng dụng truyền file BT03 · Nhóm 02

Ứng dụng Java Swing chọn file, kết nối tới máy nhận và hiển thị tiến trình, tốc độ, trạng thái cùng kết quả kiểm tra SHA-256. Phần giao diện do Đạt phụ trách; phần UDP cửa sổ trượt (Go-Back-N & Selective Repeat) do Minh phụ trách; các lựa chọn truyền tải dùng TCP, UDP Stop-and-Wait, UDP Go-Back-N hoặc UDP Selective Repeat.

## Chọn phiên bản để chạy

- **Giao diện Swing:** chạy cùng phiên bản ở cả máy gửi và máy nhận theo hướng dẫn bên dưới.
- **Dòng lệnh của Quân:** [hướng dẫn Stop-and-Wait](docs/udp-stop-and-wait.md) cho [UdpStopAndWait.java](UdpStopAndWait.java). Khi demo giữa hai mạng, nhập tên máy chủ thay cho địa chỉ IP trong ví dụ.

Hai bản UDP dùng cùng cổng 6021 nhưng khác định dạng gói và quy ước ACK. Dùng Swing với Swing hoặc dòng lệnh với dòng lệnh. Chỉ bật một bộ nhận trên mỗi cổng UDP của máy.

## Chạy trên Windows

Cần JDK 11 trở lên, với `java` và `javac` có trong `PATH`. Mở PowerShell ở thư mục dự án rồi chạy:

```powershell
.\run.ps1
```

Chỉ biên dịch, không mở cửa sổ ứng dụng:

```powershell
.\run.ps1 -CompileOnly
```

Script dùng `javac --release 11`; không cần Maven cài sẵn. Maven vẫn có thể dùng với `mvn clean package`.

Chạy thử toàn bộ ba cách truyền không mở giao diện (kiểm tra loopback trên `127.0.0.1`):

```powershell
.\run.ps1 -SmokeTest
.\run.ps1 -SmokeTest -Repeat 3
```

`-Repeat` lặp bài thử 50 MiB ở 0% mất gói (từ 1 đến 10 lần). Mỗi lần chạy script còn thử thêm file TCP rỗng và file UDP 128 KiB có mô phỏng mất 15% gói DATA, rồi so sánh kích thước và SHA-256 file đã nhận. Bài thử nhỏ ở 15% chỉ kiểm tra cơ chế gửi lại, chưa thay thế bài đo file 50 MB ở 15% cho báo cáo.

## Chạy thử giữa hai máy

1. Cả hai máy dùng cùng bản build và cùng giao thức truyền. Trên máy nhận, mở ứng dụng, chọn thư mục đích và bật receiver/server. Cổng mặc định của TCP là `6020`; UDP là `6021`.
2. Trên máy gửi, nhập tên máy chủ (tên miền DDNS, tên máy trong VPN hoặc bí danh trong tệp `hosts`). Chỉ dùng `localhost` khi thử trên cùng máy. Chọn file và giao thức rồi bắt đầu gửi. Stop-and-Wait dùng cửa sổ `1`; chọn cửa sổ lớn hơn `1` cho Go-Back-N (ví dụ `16` hoặc `32`).
3. Đối chiếu trạng thái bên gửi và log bên nhận; kiểm tra file đã lưu có cùng kích thước và SHA-256 với file ban đầu. Không ghi nhận một lượt thử thành công chỉ dựa vào thanh tiến trình đã chạm 100%.
4. Để kiểm tra thuật toán gửi lại, bật mô phỏng mất gói DATA của UDP trên máy nhận. Tắt tính năng này khi đo so sánh cả ba giao thức.

## Đo số liệu cho báo cáo

- Dùng cùng hai máy ở hai mạng vật lý khác nhau và cùng một file tối thiểu 50 MB. Đặt mức mất gói ở tầng mạng bằng Clumsy hoặc `tc netem`, lần lượt `0%` và `15%`. Tránh áp dụng mất gói hai lần.
- Đo TCP, UDP Stop-and-Wait và UDP Go-Back-N ở mỗi mức, tối thiểu ba lần mỗi tổ hợp (18 lượt). Giữ kích thước cửa sổ Go-Back-N cố định trong loạt đo.
- Lưu log, ghi mỗi lượt vào CSV gồm giao thức, kích thước file, cửa sổ, mức mất gói, thời gian, tốc độ, số lần gửi lại, SHA-256 và trạng thái. Dùng Wireshark để đếm TCP Retransmission và chụp gói UDP có tiền tố `G021`. Dùng số liệu thực tế để lập biểu đồ.

Trên Windows, nếu tường lửa máy nhận chặn kết nối, cho phép Java trên mạng tin cậy hoặc thêm quy tắc inbound riêng cho TCP/6020 và UDP/6021. Cổng UDP không thể được mở bằng quy tắc TCP. Tường lửa/router của mạng đích cũng phải cho phép lưu lượng tới máy nhận. Giữa hai mạng, dùng VPN hoặc cấu hình định tuyến/port-forwarding có kiểm soát; địa chỉ `127.0.0.1` chỉ trỏ về chính máy đang chạy ứng dụng. Không công khai cổng nhận ra Internet nếu chưa cần.

## Hợp đồng giao thức

- Mã nhóm: `G021`
- TCP: cổng mặc định `6020`; phần nhận và gửi TCP hiện có dùng header gồm mã nhóm, loại thông điệp, độ dài tên file, tên file UTF-8, kích thước, SHA-256 và tiếp đó là các byte file. Server chỉ báo thành công sau khi checksum nhận được khớp.
- **CLI kiểm thử cửa sổ trượt (Minh):** chạy `bt03tcpnhom02.SlidingWindowCli` để gửi Go-Back-N / Selective Repeat với kích thước cửa sổ tùy chọn và xuất số liệu gói gửi, gửi lại, timeout, ACK trùng ra CSV:

```powershell
.\run.ps1 -CompileOnly
java -cp .build/classes bt03tcpnhom02.SlidingWindowCli bench 262144 15 4,8,16,32 3 results_sliding_window.csv
```

- UDP: cổng mặc định `6021`; các chế độ UDP dùng chung chuỗi gói `META/META_SR → META_ACK → DATA/(ACK|SACK) → FIN → RESULT`. Stop-and-Wait/Go-Back-N dùng ACK tích lũy; Selective Repeat dùng `SACK` từng gói và đệm gói ngoài thứ tự tại receiver. Xem [định dạng gói UDP](docs/udp-wire.md) để tích hợp.

## Phạm vi kiểm thử

Chạy các bài kiểm tra bằng lệnh thật và ghi lại kết quả trước khi đưa vào báo cáo. Kiểm thử loopback trên một máy không chứng minh khả năng kết nối qua hai mạng. Tại thời điểm chuẩn bị hướng dẫn này chưa có log hay bằng chứng chạy giữa hai mạng; nhóm cần thực hiện lượt đó trên hai endpoint có thể truy cập nhau.
