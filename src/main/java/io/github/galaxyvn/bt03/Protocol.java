package io.github.galaxyvn.bt03;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;

/**
 * Tham số riêng của nhóm 03 và các hàm dùng chung. Mọi số nguyên gửi đi theo thứ tự byte mạng
 * (big-endian): ByteBuffer và DataOutputStream đều mặc định như vậy.
 * <p>
 * Mọi gói (TCP và UDP) bắt đầu bằng 4 byte ASCII "G031" rồi 1 byte loại gói.
 */
final class Protocol {

    static final String GROUP_ID = "G031";
    static final byte[] MAGIC = GROUP_ID.getBytes(StandardCharsets.US_ASCII);
    static final int TCP_PORT = 6000 + 10 * 3; // 6030
    static final int UDP_PORT = TCP_PORT + 1;  // 6031
    static final double GROUP_LOSS = 0.05;     // 5% × ((3 mod 3) + 1)

    /** Độ dài phần đầu chung: 4 byte định danh + 1 byte loại. */
    static final int HEAD = MAGIC.length + 1;

    // Loại gói TCP
    static final byte TCP_FILE = 'F';
    static final byte TCP_RESULT = 'R';

    // Loại gói UDP
    static final byte START = 'S';
    static final byte DATA = 'D';
    static final byte ACK = 'A';
    static final byte FIN = 'E';
    static final byte RESULT = 'R';

    static final long MAX_FILE_SIZE = 4L << 30;

    /** Báo tiến độ truyền: số byte đã xong trên tổng số byte. */
    interface Progress {

        void update(long done, long total);
    }

    private Protocol() {
    }

    static boolean hasMagic(byte[] data, int offset, int length) {
        if (length < HEAD) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[offset + i] != MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /** Bộ đệm gói UDP đã ghi sẵn "G031" và loại gói. */
    static ByteBuffer packet(int capacity, byte type) {
        return ByteBuffer.allocate(capacity).put(MAGIC).put(type);
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // mọi Java runtime đều có SHA-256
        }
    }

    static String hex(byte[] hash) {
        return String.format("%064x", new BigInteger(1, hash));
    }

    /** Chỉ giữ phần tên cuối cùng của tên tệp do máy kia gửi tới. */
    static String safeName(String name) {
        String last = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
                .replaceAll("[:*?\"<>|\\p{Cntrl}]", "_")
                .trim();
        return last.isEmpty() || last.matches("\\.+") ? "tep-nhan-duoc" : last;
    }

    /** Tạo tệp rỗng cùng tên với tệp gốc; "anh (1).png" khi tên đã có. */
    static Path reserve(Path dir, String fileName) throws IOException {
        Files.createDirectories(dir);
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String extension = dot > 0 ? fileName.substring(dot) : "";
        String candidate = fileName;
        for (int i = 1; ; i++) {
            try {
                return Files.createFile(dir.resolve(candidate));
            } catch (FileAlreadyExistsException e) {
                candidate = base + " (" + i + ")" + extension;
            }
        }
    }

    /** IPv4 đầu tiên của máy nằm trong dải Tailscale 100.64.0.0/10, hoặc "" khi Tailscale tắt. */
    static String tailscaleIPv4() {
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    byte[] bytes = address.getAddress();
                    if (bytes.length == 4 && (bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (SocketException e) {
            // Không đọc được danh sách card mạng: người dùng tự nhập địa chỉ.
        }
        return "";
    }

    static boolean isIpLiteral(String host) {
        return host.matches("[0-9.]+") || host.contains(":");
    }

    static void daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }
}
