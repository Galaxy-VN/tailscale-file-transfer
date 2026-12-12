package io.github.galaxyvn.bt03;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * Bên gửi UDP tin cậy theo Go-Back-N. Cửa sổ = 1 chính là stop-and-wait: gửi một gói, chờ ACK,
 * hết timeout thì gửi lại.
 * <pre>
 * START : G031 | 'S' | phiên (int) | kích thước tệp (long) | kích thước mảnh (int) | số gói (int) | độ dài tên (short) | tên UTF-8
 * DATA  : G031 | 'D' | phiên (int) | số thứ tự (int) | dữ liệu (tối đa kích thước mảnh)
 * ACK   : G031 | 'A' | phiên (int) | số thứ tự gói tiếp theo bên nhận đang chờ (int, ACK cộng dồn)
 * FIN   : G031 | 'E' | phiên (int)
 * RESULT: G031 | 'R' | phiên (int) | SHA-256 của tệp bên nhận đã lưu (32 byte)
 * </pre>
 */
final class UdpSender {

    static final int DATA_HEADER = Protocol.HEAD + 8;
    private static final int CONTROL_TRIES = 50;

    private UdpSender() {
    }

    static Result send(String host, Path file, int window, int chunk, int timeoutMs,
            Protocol.Progress progress, Consumer<String> log) throws IOException {
        long size = Files.size(file);
        long count = (size + chunk - 1) / chunk;
        if (count > Integer.MAX_VALUE) {
            throw new IOException("Tệp quá lớn so với kích thước mảnh.");
        }
        int total = (int) count;
        int session = ThreadLocalRandom.current().nextInt();
        String mode = window == 1 ? "UDP stop-and-wait" : "UDP Go-Back-N";
        InetAddress server = InetAddress.getByName(host);

        try (DatagramSocket socket = new DatagramSocket();
                FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            socket.connect(server, Protocol.UDP_PORT); // chỉ nhận gói từ đúng server
            long start = System.nanoTime();

            byte[] name = file.getFileName().toString().getBytes(StandardCharsets.UTF_8);
            ByteBuffer hello = Protocol.packet(Protocol.HEAD + 22 + name.length, Protocol.START)
                    .putInt(session).putLong(size).putInt(chunk).putInt(total)
                    .putShort((short) name.length).put(name);
            exchange(socket, hello, Protocol.ACK, session, timeoutMs, log);

            MessageDigest sha256 = Protocol.sha256();
            byte[] out = new byte[DATA_HEADER + chunk];
            byte[] in = new byte[1500];
            DatagramPacket reply = new DatagramPacket(in, in.length);
            int base = 0;      // gói cũ nhất chưa được ACK
            int next = 0;      // gói sẽ gửi lần đầu tiếp theo
            int hashed = 0;    // các gói gửi lần đầu theo đúng thứ tự, nên băm lúc đó là đủ
            long sent = 0;
            long retransmits = 0;
            long deadline = 0;
            while (base < total) {
                while (next < total && next < base + window) {
                    int length = sendData(socket, channel, out, session, next, chunk, size);
                    if (next == hashed) {
                        sha256.update(out, DATA_HEADER, length);
                        hashed++;
                    }
                    if (base == next) {
                        deadline = System.nanoTime() + timeoutMs * 1_000_000L;
                    }
                    next++;
                    sent++;
                }
                long waitMs = (deadline - System.nanoTime()) / 1_000_000L;
                try {
                    socket.setSoTimeout((int) Math.max(1, waitMs));
                    socket.receive(reply);
                    int ack = readAck(reply, session, log);
                    if (ack > base) {
                        base = Math.min(ack, total);
                        progress.update(Math.min((long) base * chunk, size), size);
                        deadline = System.nanoTime() + timeoutMs * 1_000_000L;
                    }
                } catch (SocketTimeoutException e) {
                    // Go-Back-N: gửi lại toàn bộ các gói đã gửi mà chưa được ACK.
                    for (int seq = base; seq < next; seq++) {
                        sendData(socket, channel, out, session, seq, chunk, size);
                    }
                    retransmits += next - base;
                    sent += next - base;
                    deadline = System.nanoTime() + timeoutMs * 1_000_000L;
                } catch (PortUnreachableException e) {
                    throw new IOException("Server chưa mở cổng UDP " + Protocol.UDP_PORT + ".", e);
                }
            }

            ByteBuffer fin = Protocol.packet(Protocol.HEAD + 4, Protocol.FIN).putInt(session);
            ByteBuffer result = exchange(socket, fin, Protocol.RESULT, session, timeoutMs, log);
            long nanos = System.nanoTime() - start;
            byte[] remote = new byte[32];
            result.get(remote);
            byte[] local = sha256.digest();
            return new Result(mode, size, nanos, sent, retransmits, Arrays.equals(local, remote), Protocol.hex(local));
        }
    }

    /** Đọc mảnh số seq từ tệp và gửi; trả về số byte dữ liệu của mảnh. */
    private static int sendData(DatagramSocket socket, FileChannel channel, byte[] out, int session, int seq,
            int chunk, long size) throws IOException {
        long position = (long) seq * chunk;
        int length = (int) Math.min(chunk, size - position);
        ByteBuffer.wrap(out).put(Protocol.MAGIC).put(Protocol.DATA).putInt(session).putInt(seq);
        ByteBuffer body = ByteBuffer.wrap(out, DATA_HEADER, length);
        while (body.hasRemaining()) {
            if (channel.read(body, position + body.position() - DATA_HEADER) < 0) {
                throw new IOException("Tệp bị thay đổi trong lúc gửi.");
            }
        }
        socket.send(new DatagramPacket(out, DATA_HEADER + length));
        return length;
    }

    /** Số ACK trong gói, hoặc -1 khi gói không phải ACK của phiên này. */
    private static int readAck(DatagramPacket packet, int session, Consumer<String> log) {
        ByteBuffer body = check(packet, Protocol.ACK, session, log);
        return body == null ? -1 : body.getInt();
    }

    /** Phần sau "phiên" của gói nếu đúng định danh, loại và phiên; ngược lại null (gói sai định danh được ghi log). */
    private static ByteBuffer check(DatagramPacket packet, byte type, int session, Consumer<String> log) {
        byte[] data = packet.getData();
        int length = packet.getLength();
        if (!Protocol.hasMagic(data, packet.getOffset(), length)) {
            log.accept("[UDP] Bỏ gói sai định danh từ " + packet.getSocketAddress());
            return null;
        }
        ByteBuffer body = ByteBuffer.wrap(data, packet.getOffset(), length);
        body.position(body.position() + Protocol.MAGIC.length);
        if (length < Protocol.HEAD + 4 || body.get() != type || body.getInt() != session) {
            return null;
        }
        return body;
    }

    /** Gửi gói điều khiển, gửi lại khi hết timeout cho tới khi nhận được gói trả lời đúng loại. */
    private static ByteBuffer exchange(DatagramSocket socket, ByteBuffer request, byte replyType, int session,
            int timeoutMs, Consumer<String> log) throws IOException {
        DatagramPacket out = new DatagramPacket(request.array(), request.position());
        byte[] in = new byte[1500];
        DatagramPacket reply = new DatagramPacket(in, in.length);
        socket.setSoTimeout(timeoutMs);
        for (int attempt = 0; attempt < CONTROL_TRIES; attempt++) {
            socket.send(out);
            long until = System.nanoTime() + timeoutMs * 1_000_000L;
            try {
                while (true) {
                    socket.setSoTimeout((int) Math.max(1, (until - System.nanoTime()) / 1_000_000L));
                    socket.receive(reply);
                    ByteBuffer body = check(reply, replyType, session, log);
                    if (body != null) {
                        return body;
                    }
                }
            } catch (SocketTimeoutException e) {
                // gửi lại
            } catch (PortUnreachableException e) {
                throw new IOException("Server chưa mở cổng UDP " + Protocol.UDP_PORT + ".", e);
            }
        }
        throw new IOException("Server không phản hồi sau " + CONTROL_TRIES + " lần gửi.");
    }
}
