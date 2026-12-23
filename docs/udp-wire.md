# Giao thức truyền file UDP G021

`UdpTransferService` dùng chung một giao thức cho Stop-and-Wait, Go-Back-N và Selective Repeat. Client đặt `windowSize = 1` để chạy Stop-and-Wait; `2..64` bật cửa sổ Go-Back-N hoặc Selective Repeat. Tất cả số nguyên nhiều byte dùng thứ tự byte mạng (big-endian). Mỗi datagram tối đa 1.200 byte, mỗi khối DATA tối đa 1.000 byte.

## Header chung

| Trường | Kích thước | Nội dung |
|---|---:|---|
| Mã nhóm | 4 byte | ASCII `G021` |
| Phiên bản | 1 byte | `1` |
| Loại gói | 1 byte | `1..8` như bảng dưới |
| Session ID | 8 byte | Số nguyên có dấu 64-bit, do client tạo ngẫu nhiên |

## Loại gói và phần thân

| Type | Tên | Phần thân |
|---:|---|---|
| 1 | META | Tên file UTF-8 (độ dài `u16` + dữ liệu); kích thước file (`i64`); SHA-256 32 byte; kích thước DATA (`u16`, 1.000); tổng số DATA (`i32`); cửa sổ (`u16`) |
| 2 | META_ACK | Trạng thái (`u8`: 1 thành công, 0 từ chối); thông báo UTF-8 (độ dài `u16` + dữ liệu) |
| 3 | DATA | Số thứ tự bắt đầu từ 0 (`i32`); độ dài payload (`u16`); nội dung file |
| 4 | ACK | Số thứ tự tiếp theo receiver đang chờ (`i32`), tức ACK tích lũy (Stop-and-Wait / Go-Back-N) |
| 5 | FIN | Rỗng; báo client đã gửi hết DATA và yêu cầu receiver kiểm tra file |
| 6 | RESULT | Trạng thái (`u8`); thông báo UTF-8 (độ dài `u16` + dữ liệu); SHA-256 receiver tính được (32 byte) |
| 7 | META_SR | Giống `META`, dùng để yêu cầu chế độ **Selective Repeat** |
| 8 | SACK | Số thứ tự gói đã nhận (`i32`), ACK chọn lọc cho từng gói (Selective Repeat) |

Gói cuối có thể ngắn hơn 1.000 byte. File rỗng có tổng số DATA bằng 0.

- **Stop-and-Wait / Go-Back-N (`META` + `ACK`):** Receiver chỉ ghi gói có số thứ tự đúng bằng `nextExpected`; gói cũ hoặc ngoài thứ tự bị bỏ và trả ACK tích lũy hiện tại. Client Go-Back-N gửi các gói trong cửa sổ, đợi ACK, rồi gửi lại toàn bộ gói chưa được xác nhận khi timeout. Stop-and-Wait là cùng cơ chế với cửa sổ một gói.
- **Selective Repeat (`META_SR` + `SACK`):** Receiver đệm các gói đến ngoài thứ tự nằm trong cửa sổ `[nextExpected, nextExpected + windowSize - 1]`, ghi tuần tự vào file tạm ngay khi lấp đủ khoảng trống và trả `SACK(seq)` cho từng gói hợp lệ (gói trùng cũng được re-ACK). Client quản lý timer riêng cho từng gói chưa xác nhận và **chỉ gửi lại gói đã timeout**.

Receiver chỉ trả RESULT thành công khi số byte nhận đủ và SHA-256 khớp với META. Client cũng so sánh digest trong RESULT với digest đã tính trước khi gửi. META và FIN được gửi lại có giới hạn nếu mất phản hồi; DATA được truyền lại có giới hạn khi mất ACK. Receiver mô phỏng mất gói bằng cách bỏ ngẫu nhiên DATA trước khi ghi hoặc ACK; các gói điều khiển không bị giả lập mất.

## API để tích hợp giao diện

```java
UdpTransferService receiver = new UdpTransferService();
receiver.start(6021, outputDirectory, 15, logger);
int boundPort = receiver.getLocalPort(); // hữu ích khi start(0, ...) trong test
// Khi dừng ứng dụng hoặc đổi cấu hình: receiver.close();

TcpClientService.TransferResult result = UdpTransferService.sendFile(
        host, 6021, selectedFile, windowSize, progressListener);

// Chọn rõ chế độ (STOP_AND_WAIT, GO_BACK_N, SELECTIVE_REPEAT) và lấy thống kê gửi lại:
UdpTransferService.UdpTransferStats stats = UdpTransferService.sendFileWithStats(
        host, 6021, selectedFile, UdpTransferService.UdpMode.SELECTIVE_REPEAT,
        windowSize, progressListener);
```

`start` bind cổng ngay và chạy thread nhận nền; `start(0, ...)` xin cổng tạm của hệ điều hành. `getLocalPort()` trả cổng đã bind hoặc `-1` khi đã dừng. `close()` đóng socket và dọn file tạm đang nhận. `sendFile` chạy đồng bộ nên giao diện Swing nên gọi từ `SwingWorker`; listener báo trạng thái và số byte đã được ACK. Receiver chỉ xử lý một file đang truyền tại một thời điểm.

File nhận được lưu trong thư mục đích với tên duy nhất (`name.ext`, `name (1).ext`, ...); dữ liệu chưa hoàn tất nằm trong file `.g021-*.part` và bị xóa khi timeout hoặc đóng receiver.
