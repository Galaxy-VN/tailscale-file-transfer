package io.github.galaxyvn.bt03;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * Bên nhận UDP (chạy trên server). Định dạng gói xem {@link UdpSender}. Bên nhận Go-Back-N chỉ nhận
 * gói đúng số thứ tự đang chờ; gói trùng hoặc đến sớm bị bỏ và được trả lại ACK cộng dồn.
 * ACK luôn gửi về đúng địa chỉ IP:cổng đọc từ DatagramPacket, nên đi được qua NAT và qua chế độ
 * quarantine của Tailscale node sharing (server không tự mở kết nối mới tới client).
 * <p>
 * shortcut: mỗi lúc chỉ nhận một phiên; phiên mới thay phiên đang dở. Đủ cho demo một client gửi.
 */
final class UdpReceiver {

    private final DatagramSocket socket;
    private final Path dir;
    private final Consumer<String> log;
    /** Công tắc giả lập mất gói bên nhận: tỉ lệ bỏ gói DATA, 0 là tắt. Chỉ dùng để kiểm thử gửi lại. */
    private volatile double dropRate;

    // Trạng thái phiên đang nhận; chỉ luồng nhận đọc/ghi.
    private int session;
    private boolean active;
    private SocketAddress sender;
    private Path target;
    private OutputStream file;
    private MessageDigest sha256;
    private String name;
    private long size;
    private int total;
    private int expected;
    private long dropped;
    private long discarded;
    private long dataPackets;
    // Phiên vừa xong, để trả lời lại khi gói RESULT bị mất và bên gửi gửi lại FIN.
    private int doneSession;
    private byte[] doneResult;

    UdpReceiver(String bindAddress, Path dir, Consumer<String> log) throws IOException {
        this.socket = new DatagramSocket(new InetSocketAddress(bindAddress, Protocol.UDP_PORT));
        this.dir = dir;
        this.log = log;
    }

    void setDropRate(double rate) {
        dropRate = rate;
    }

    void start() {
        Protocol.daemon("udp-receive", this::run);
    }

    private void run() {
        byte[] buffer = new byte[65_535];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        while (!socket.isClosed()) {
            try {
                packet.setLength(buffer.length);
                socket.receive(packet);
                handle(packet);
            } catch (IOException e) {
                log.accept("[UDP] Lỗi: " + e.getMessage());
                abort();
            }
        }
    }

    private void handle(DatagramPacket packet) throws IOException {
        int length = packet.getLength();
        if (!Protocol.hasMagic(packet.getData(), 0, length)) {
            log.accept("[UDP] Bỏ gói sai định danh từ " + packet.getSocketAddress());
            return;
        }
        if (length < Protocol.HEAD + 4) {
            return;
        }
        ByteBuffer body = ByteBuffer.wrap(packet.getData(), 0, length);
        body.position(Protocol.MAGIC.length);
        byte type = body.get();
        int id = body.getInt();
        switch (type) {
            case Protocol.START:
                onStart(packet, body, id);
                break;
            case Protocol.DATA:
                onData(packet, body, id);
                break;
            case Protocol.FIN:
                onFin(packet, id);
                break;
            default:
                log.accept("[UDP] Bỏ gói loại không hợp lệ: " + (char) type);
        }
    }

    private void onStart(DatagramPacket packet, ByteBuffer body, int id) throws IOException {
        if (active && id == session) {
            ack(packet.getSocketAddress()); // START bị gửi lại vì ACK trước bị mất
            return;
        }
        long newSize = body.getLong();
        int chunk = body.getInt();
        int newTotal = body.getInt();
        int nameLength = body.getShort() & 0xFFFF;
        if (newSize < 0 || newSize > Protocol.MAX_FILE_SIZE || chunk <= 0 || newTotal < 0
                || nameLength > body.remaining()) {
            log.accept("[UDP] Bỏ gói START không hợp lệ từ " + packet.getSocketAddress());
            return;
        }
        byte[] nameBytes = new byte[nameLength];
        body.get(nameBytes);
        if (active) {
            log.accept("[UDP] Hủy phiên đang dở để nhận phiên mới.");
            abort();
        }
        name = Protocol.safeName(new String(nameBytes, StandardCharsets.UTF_8));
        target = Protocol.reserve(dir, name);
        file = new BufferedOutputStream(Files.newOutputStream(target), 1 << 16);
        sha256 = Protocol.sha256();
        session = id;
        sender = packet.getSocketAddress();
        size = newSize;
        total = newTotal;
        expected = 0;
        dropped = 0;
        discarded = 0;
        dataPackets = 0;
        active = true;
        double rate = dropRate;
        log.accept("[UDP] Đang nhận " + name + " (" + size + " byte, " + total + " gói) từ " + sender
                + (rate > 0 ? ", giả lập mất gói " + Math.round(rate * 100) + "%" : ""));
        ack(sender);
    }

    private void onData(DatagramPacket packet, ByteBuffer body, int id) throws IOException {
        if (!active || id != session || !packet.getSocketAddress().equals(sender) || body.remaining() < 4) {
            return;
        }
        double rate = dropRate;
        if (rate > 0 && ThreadLocalRandom.current().nextDouble() < rate) {
            dropped++;
            return; // coi như gói chưa từng tới
        }
        dataPackets++;
        int seq = body.getInt();
        if (seq == expected && expected < total) {
            file.write(body.array(), body.position(), body.remaining());
            sha256.update(body.array(), body.position(), body.remaining());
            expected++;
        } else {
            discarded++; // gói trùng (đã nhận) hoặc đến sớm (thiếu gói trước nó)
        }
        ack(sender);
    }

    private void onFin(DatagramPacket packet, int id) throws IOException {
        if (doneResult != null && id == doneSession) {
            reply(packet.getSocketAddress(), doneResult);
            return;
        }
        if (!active || id != session || expected < total) {
            return;
        }
        file.close();
        byte[] hash = sha256.digest();
        long written = Files.size(target);
        active = false;
        doneSession = id;
        doneResult = Protocol.packet(Protocol.HEAD + 4 + 32, Protocol.RESULT).putInt(id).put(hash).array();
        reply(packet.getSocketAddress(), doneResult);
        double realLoss = dataPackets + dropped == 0 ? 0 : 100.0 * dropped / (dataPackets + dropped);
        log.accept(String.format("[UDP] Đã nhận %s (%d byte), SHA-256 %s%n"
                + "      gói DATA tới: %d, bỏ do giả lập: %d (%.2f%%), bỏ do trùng/sai thứ tự: %d",
                name, written, Protocol.hex(hash), dataPackets + dropped, dropped, realLoss, discarded));
        file = null;
        target = null;
    }

    private void ack(SocketAddress to) throws IOException {
        reply(to, Protocol.packet(Protocol.HEAD + 8, Protocol.ACK).putInt(session).putInt(expected).array());
    }

    private void reply(SocketAddress to, byte[] data) throws IOException {
        socket.send(new DatagramPacket(data, data.length, to));
    }

    /** Bỏ phiên đang dở và xóa tệp nhận dở. */
    private void abort() {
        if (!active) {
            return;
        }
        active = false;
        try {
            file.close();
        } catch (IOException ignored) {
            // vẫn xóa tệp bên dưới
        }
        TcpTransfer.deleteQuietly(target);
        file = null;
        target = null;
    }
}
