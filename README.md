# Remote Desktop Access (Java)

Phần mềm truy cập màn hình máy tính từ xa: Server chụp và nén khung hình màn hình, truyền qua TCP Socket; Client hiển thị và gửi sự kiện chuột, bàn phím về Server để điều khiển.

Đồ án môn Lập Trình Mạng Máy Tính – Nhóm 02, lớp 26-27-HK1B-T5-CA34-23DTHE2.

## Yêu cầu

- JDK 17 trở lên (đã kiểm thử với JDK 21). Cần bản JDK đầy đủ, không dùng bản `headless`, vì Server cần AWT để chụp màn hình.
- Hệ điều hành có màn hình đồ họa (Windows, macOS hoặc Linux với X11).

## Biên dịch và kiểm thử

```bash
./build.sh
```

Lệnh này biên dịch mã nguồn vào thư mục `out/` và chạy 17 kiểm thử: mã hóa thông điệp, GZIP lossless, JPEG, và một phiên làm việc thật qua socket loopback.

## Chạy

Trên máy được điều khiển (Server):

```bash
java -cp out rda.server.ServerMain 5900 15
```

Tham số: cổng (mặc định 5900), số khung hình mỗi giây mục tiêu (mặc định 15).

Trên máy điều khiển (Client):

```bash
java -cp out rda.client.ClientMain <IP_server> 5900 jpeg 70
```

Tham số: IP Server, cổng, phương pháp nén (`gzip` hoặc `jpeg`), chất lượng JPEG 1–100.

## Đo đạc cho báo cáo

```bash
java -Dstdout.encoding=UTF-8 -cp out rda.tools.Benchmark 10 15
```

Công cụ đo tỷ lệ nén, thời gian nén, FPS và băng thông cho GZIP và JPEG ở các mức chất lượng 50, 75, 90, và in kết quả dạng bảng. Nên chạy trên hai máy trong LAN với nội dung màn hình thực tế (văn bản, video) để có số liệu đại diện. Màn hình toàn một màu cho tỷ lệ nén không có ý nghĩa.

## Giao thức

Mỗi thông điệp: 1 byte kiểu, 4 byte độ dài nội dung (big-endian), nội dung.

| Kiểu | Tên | Chiều | Nội dung |
|---|---|---|---|
| 0x01 | HELLO | Client → Server | version (int), codec (byte), chất lượng JPEG (byte) |
| 0x02 | FRAME | Server → Client | width (int), height (int), codec (byte), dữ liệu nén |
| 0x03 | MOUSE | Client → Server | action (byte: 0 MOVE, 1 PRESS, 2 RELEASE), x, y (int), nút (byte) |
| 0x04 | KEY | Client → Server | action (byte: 0 PRESS, 1 RELEASE), mã phím VK (int) |
| 0x05 | BYE | Hai chiều | không có nội dung |

## Cấu trúc mã nguồn

```
src/main/java/rda/
  network/   Message, MessageCodec (đóng gói/giải mã), Codec (GZIP/JPEG)
  capture/   FrameSource, ScreenCapturer (Robot), FrameEncoder (nén/giải nén)
  server/    RemoteServer (phiên làm việc, 3 luồng), InputInjector (Robot), ServerMain
  client/    RemoteClient (kết nối, nhận khung hình), ViewerFrame (Swing), ClientMain
  tools/     Benchmark
src/test/java/rda/TestAll.java
```

Server dùng hàng đợi giới hạn 2 khung hình: khi mạng chậm, khung cũ bị bỏ để luôn gửi trạng thái mới nhất.

## Hạn chế đã biết

- Đường truyền không mã hóa và không có xác thực. Chỉ dùng trong mạng LAN tin cậy.
- Mỗi Server phục vụ một Client tại một thời điểm.
- Không hỗ trợ cuộn chuột, truyền âm thanh, truyền tệp.
- Sự kiện phím dùng mã VK của Java nên bố cục bàn phím hai máy nên giống nhau để ký tự đúng.
- Robot không điều khiển được cửa sổ bảo mật của hệ điều hành (ví dụ màn hình UAC trên Windows).
- Không chụp được nhiều màn hình; chỉ màn hình chính.
