package io.github.galaxyvn.bt03;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Chế độ TCP (dựa trên phần gửi tệp của ChatPeer Bài 04).
 * <pre>
 * Client → Server: "G031" | 'F' | tên tệp (writeUTF) | kích thước (long 8 byte) | nội dung tệp
 * Server → Client: "G031" | 'R' | SHA-256 của các byte đã lưu (32 byte)
 * </pre>
 * Thời gian đo từ lúc bắt đầu kết nối tới lúc nhận gói 'R', nên đã gồm bắt tay 3 bước.
 */
final class TcpTransfer {

    private static final int BUFFER_SIZE = 64 * 1024;

    private TcpTransfer() {
    }

    static Result send(String host, Path file, Protocol.Progress progress) throws IOException {
        long size = Files.size(file);
        MessageDigest sha256 = Protocol.sha256();
        byte[] buffer = new byte[BUFFER_SIZE];
        long start = System.nanoTime();
        try (Socket socket = new Socket(); InputStream source = Files.newInputStream(file)) {
            socket.connect(new InetSocketAddress(host, Protocol.TCP_PORT), 10_000);
            socket.setSoTimeout(120_000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), BUFFER_SIZE));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            out.write(Protocol.MAGIC);
            out.writeByte(Protocol.TCP_FILE);
            out.writeUTF(file.getFileName().toString());
            out.writeLong(size);
            long done = 0;
            while (done < size) {
                int count = source.read(buffer, 0, (int) Math.min(buffer.length, size - done));
                if (count < 0) {
                    throw new IOException("Tệp bị thay đổi trong lúc gửi.");
                }
                out.write(buffer, 0, count);
                sha256.update(buffer, 0, count);
                done += count;
                progress.update(done, size);
            }
            out.flush();

            byte[] head = new byte[Protocol.HEAD];
            in.readFully(head);
            if (!Protocol.hasMagic(head, 0, head.length) || head[4] != Protocol.TCP_RESULT) {
                throw new IOException("Server trả về gói sai định danh.");
            }
            byte[] remote = new byte[32];
            in.readFully(remote);
            long nanos = System.nanoTime() - start;
            byte[] local = sha256.digest();
            return new Result("TCP", size, nanos, -1, -1, Arrays.equals(local, remote), Protocol.hex(local));
        }
    }

    /** Server TCP: mỗi kết nối nhận một tệp trên một luồng riêng. */
    static void serve(String bindAddress, Path dir, Consumer<String> log) throws IOException {
        ServerSocket server = new ServerSocket(Protocol.TCP_PORT, 50, InetAddress.getByName(bindAddress));
        Protocol.daemon("tcp-accept", () -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    Protocol.daemon("tcp " + socket.getRemoteSocketAddress(), () -> receive(socket, dir, log));
                } catch (IOException e) {
                    // Một kết nối lỗi không được làm dừng server.
                }
            }
        });
    }

    private static void receive(Socket socket, Path dir, Consumer<String> log) {
        String from = socket.getRemoteSocketAddress().toString();
        Path target = null;
        try (Socket s = socket) {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), BUFFER_SIZE));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            byte[] head = new byte[Protocol.HEAD];
            in.readFully(head);
            if (!Protocol.hasMagic(head, 0, head.length) || head[4] != Protocol.TCP_FILE) {
                log.accept("[TCP] Bỏ kết nối từ " + from + ": gói sai định danh (cần " + Protocol.GROUP_ID + ").");
                return;
            }
            String name = Protocol.safeName(in.readUTF());
            long size = in.readLong();
            if (size < 0 || size > Protocol.MAX_FILE_SIZE) {
                throw new IOException("Kích thước tệp không hợp lệ: " + size);
            }
            target = Protocol.reserve(dir, name);
            log.accept("[TCP] Đang nhận " + name + " (" + size + " byte) từ " + from);
            MessageDigest sha256 = Protocol.sha256();
            byte[] buffer = new byte[BUFFER_SIZE];
            try (OutputStream file = Files.newOutputStream(target)) {
                long done = 0;
                while (done < size) {
                    int count = (int) Math.min(buffer.length, size - done);
                    in.readFully(buffer, 0, count);
                    file.write(buffer, 0, count);
                    sha256.update(buffer, 0, count);
                    done += count;
                }
            }
            byte[] hash = sha256.digest();
            out.write(Protocol.MAGIC);
            out.writeByte(Protocol.TCP_RESULT);
            out.write(hash);
            out.flush();
            target = null; // tệp đã đủ, không xóa
            log.accept("[TCP] Đã nhận " + name + ", SHA-256 " + Protocol.hex(hash));
        } catch (IOException e) {
            log.accept("[TCP] Lỗi khi nhận từ " + from + ": " + e.getMessage());
        } finally {
            deleteQuietly(target); // không để lại tệp nhận dở
        }
    }

    static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Lỗi gốc quan trọng hơn.
        }
    }
}
