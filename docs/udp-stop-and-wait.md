# UDP Stop-and-Wait (Quan – G021)

Module truyền file qua UDP có cơ chế tin cậy: chia file thành gói có số thứ tự, gửi từng gói và chờ ACK, tự gửi lại khi hết thời gian chờ, và loại bỏ gói trùng ở bên nhận.

## Yêu cầu
- Java SE 11 trở lên

## Biên dịch
```
javac UdpStopAndWait.java
```

## Chạy
Bên nhận (chạy trước):
```
java UdpStopAndWait recv <thư_mục_lưu> <port> <tỉ_lệ_mất>
```
Ví dụ: `java UdpStopAndWait recv received 6021 0.0`

Bên gửi:
```
java UdpStopAndWait send <file> <host> <port>
```
Ví dụ: `java UdpStopAndWait send test50.bin 127.0.0.1 6021`

Trên hai máy khác mạng, `<host>` là IP VPN/public của máy nhận hoặc tên miền của máy đó.

## Cấu hình
- Cổng UDP mặc định: **6021** (nhóm 02: TCP 6020 + 1).
- Mã định danh gói: **G021** (hằng `GROUP_ID`). Mọi gói bắt đầu bằng 4 byte này; gói sai sẽ bị loại và ghi log.
- Kích thước dữ liệu mỗi gói: 1000 byte (`CHUNK`).
- Thời gian chờ ACK: 500 ms (`TIMEOUT_MS`); số lần gửi lại tối đa: 50 (`MAX_RETRIES`).
- Tỉ lệ mất gói giả lập: tham số thứ 3 của `recv`. Chỉ dùng để kiểm thử cơ chế gửi lại; **không** dùng để so sánh với TCP. Khi đo so sánh, tạo mất gói bằng clumsy (Windows) hoặc `tc netem` (Linux).

## Định dạng gói tin
| Trường | Kích thước | Ý nghĩa |
|---|---|---|
| Mã định danh | 4 byte | `G021` |
| Loại | 1 byte | 0 = META, 1 = DATA, 2 = LAST (gói cuối), 3 = ACK |
| Số thứ tự (seq) | 4 byte | Gói 0 là META; gói 1..n là dữ liệu; ACK mang seq của gói đã nhận |
| Độ dài payload | 2 byte | Số byte dữ liệu theo sau |
| Payload | n byte | Dữ liệu; gói META chứa độ dài tên, kích thước, SHA-256 và tên file |

## Kết quả
- Bên nhận ghi file vào `<thư_mục_lưu>`, kiểm tra kích thước và SHA-256, rồi in THÀNH CÔNG hoặc THẤT BẠI.
- Bên gửi ghi thời gian, thông lượng (MB/s) và số lần gửi lại vào `results_udp_saw.csv`.
