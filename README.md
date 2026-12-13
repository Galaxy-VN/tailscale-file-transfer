# BT03 – Truyền tệp: TCP so với UDP tin cậy (Nhóm 03)

Phát triển tiếp từ ứng dụng Tailscale Demo của Bài 04: vẫn dùng Tailscale node sharing để nối hai máy ở hai mạng khác nhau.

| Tham số nhóm 03 | Giá trị |
|---|---|
| Cổng TCP | 6030 |
| Cổng UDP | 6031 |
| Định danh đầu mọi gói | `G031` (4 byte ASCII) |
| Tỉ lệ mất gói khi đo | 5% |

Các giá trị này được khai báo trong `Protocol.java` (chi tiết đổi cổng xem mục **Cấu hình cổng** bên dưới).

## Yêu cầu

- JDK 11 trở lên.
- (Tùy chọn) Apache Maven 3.x hoặc IDE hỗ trợ Maven (NetBeans, IntelliJ IDEA).
- Tailscale đã cài trên hai máy; máy server (`may-a`) được chia sẻ cho máy client (`may-b`) như Bài 04.

## Cấu hình cổng

Các tham số cổng mặc định của Nhóm 03 được khai báo trong [`src/main/java/io/github/galaxyvn/bt03/Protocol.java`](src/main/java/io/github/galaxyvn/bt03/Protocol.java):

```java
static final int TCP_PORT = 6000 + 10 * 3; // 6030
static final int UDP_PORT = TCP_PORT + 1;  // 6031
```

- **Đổi cổng**: sửa giá trị `TCP_PORT` trong `Protocol.java` (`UDP_PORT` mặc định bằng `TCP_PORT + 1`, hoặc có thể gán giá trị riêng), sau đó biên dịch lại cả hai máy server và client để dùng cùng cổng.
- **Mở cổng trên Firewall (máy server)**: Windows Defender Firewall trên máy server phải cho phép Java nhận kết nối đến cổng **TCP 6030** và **UDP 6031** (hoặc cổng mới sau khi đổi). Nếu dùng `clumsy` để giả lập mất gói, cập nhật lại số cổng tương ứng trong chuỗi Filter.

## Biên dịch và chạy

Thực hiện tại thư mục gốc của dự án (nơi chứa `pom.xml`).

### Cách 1: Dùng `javac` (không cần Maven)

Biên dịch:

```bash
javac -encoding UTF-8 -d out src/main/java/io/github/galaxyvn/bt03/*.java
```

Chạy với giao diện chọn vai trò (Server / Client):

```bash
java -cp out io.github.galaxyvn.bt03.FileTransferApp
```

Hoặc chạy trực tiếp bằng tham số dòng lệnh (bỏ qua hộp thoại):

```bash
java -cp out io.github.galaxyvn.bt03.FileTransferApp server 100.x.y.z
java -cp out io.github.galaxyvn.bt03.FileTransferApp client may-a.ten-tailnet.ts.net
```

### Cách 2: Dùng Maven hoặc IDE

- **Maven CLI**:
  ```bash
  mvn compile
  java -cp target/classes io.github.galaxyvn.bt03.FileTransferApp
  ```
  (Có thể truyền thêm `server <ip-tailscale>` hoặc `client <ten-mien-MagicDNS>` ở cuối lệnh.)
- **NetBeans / IntelliJ IDEA**: mở thư mục gốc dự án (project Maven chứa `pom.xml`) và bấm **Run**.

### Hướng dẫn kết nối

- **Server (`may-a`)**: nhập IP Tailscale của chính máy (tự điền sẵn trong hộp thoại). Tệp nhận được lưu trong thư mục `received`.
- **Client (`may-b`)**: nhập **tên miền MagicDNS** của server (xem bằng `tailscale status`); ứng dụng từ chối IP gõ trực tiếp theo yêu cầu đề.
- Client gửi tệp lên server. Chiều này hợp với chế độ quarantine của node sharing: server chỉ trả lời về đúng IP:cổng của gói nhận được, không tự mở kết nối mới.

## Các chế độ truyền

| Chế độ | Cách hoạt động |
|---|---|
| TCP | Gửi tên tệp, kích thước, nội dung; server trả SHA-256 để client so khớp |
| UDP stop-and-wait | Chia tệp thành gói có số thứ tự; gửi 1 gói, chờ ACK, hết timeout thì gửi lại; bên nhận bỏ gói trùng |
| UDP cửa sổ trượt (Go-Back-N) | Gửi tối đa N gói chưa ACK (N chỉnh trong ô "Kích thước cửa sổ"); ACK cộng dồn; hết timeout thì gửi lại cả cửa sổ |

Server có ô **Giả lập mất gói UDP bên nhận** (mặc định 5%): bỏ ngẫu nhiên gói DATA để kiểm thử cơ chế gửi lại. Đề quy định **không** dùng số liệu của công tắc này để so sánh TCP/UDP; khi đo phải tắt nó và dùng clumsy.

## Định dạng gói tin

Số nguyên theo thứ tự byte mạng (big-endian).

TCP:

| Hướng | Nội dung |
|---|---|
| Client → Server | `G031` (4) · `'F'` (1) · tên tệp (2 byte độ dài + UTF-8) · kích thước (8) · nội dung tệp |
| Server → Client | `G031` (4) · `'R'` (1) · SHA-256 (32) |

UDP:

| Gói | Nội dung |
|---|---|
| START | `G031` · `'S'` · phiên (4) · kích thước tệp (8) · kích thước mảnh (4) · số gói (4) · độ dài tên (2) · tên UTF-8 |
| DATA | `G031` · `'D'` · phiên (4) · số thứ tự (4) · dữ liệu |
| ACK | `G031` · `'A'` · phiên (4) · số thứ tự gói tiếp theo đang chờ (4) |
| FIN | `G031` · `'E'` · phiên (4) |
| RESULT | `G031` · `'R'` · phiên (4) · SHA-256 (32) |

Gói không bắt đầu bằng `G031` bị bỏ và ghi vào log của cửa sổ.

## Đo đạc

1. Tạo tệp 50 MB (PowerShell): `fsutil file createnew test50.bin 52428800` (tệp toàn byte 0) hoặc dùng một video ≥ 50 MB.
2. Client chọn tệp, chế độ, số lần đo (mặc định 3), ghi điều kiện vào ô ghi chú, bấm **Gửi và đo**.
3. Mỗi lần đo được ghi thêm vào `ketqua.csv` (thư mục chạy chương trình): thời gian, thông lượng MB/s, số gói gửi, số gói gửi lại, SHA-256 khớp hay không. Cửa sổ in thêm giá trị trung bình.
4. Mất gói 5% tạo bằng clumsy (chạy Administrator trên máy nhận), ô Filter:
   ```
   tcp.DstPort == 6030 or tcp.SrcPort == 6030 or udp.DstPort == 6031 or udp.SrcPort == 6031
   ```
   Chọn Drop, Chance 5%, bấm Start; đo xong bấm Stop.
5. Kiểm chứng tỉ lệ mất thực tế: số gói gửi lại của stop-and-wait chia số gói gửi xấp xỉ tỉ lệ mất (cả gói DATA lẫn ACK đều có thể mất).

Thời gian đo bằng `System.nanoTime()` trên máy client, từ lúc mở kết nối/gửi START tới lúc nhận kết quả SHA-256 của server, nên không phụ thuộc đồng hồ hai máy.

Gợi ý: stop-and-wait chạy chậm (mỗi gói chờ trọn một RTT), tệp 50 MB khoảng 43.700 gói. Timeout nên lớn hơn RTT đo bằng `tailscale ping`.
