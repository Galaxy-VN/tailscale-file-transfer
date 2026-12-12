package io.github.galaxyvn.bt03;

/** Kết quả một lần truyền tệp, đo ở bên gửi bằng System.nanoTime(). */
final class Result {

    final String mode;
    final long bytes;
    final long nanos;
    /** Số gói dữ liệu đã gửi kể cả gửi lại; -1 với TCP vì hệ điều hành tự chia gói. */
    final long packets;
    /** Số gói dữ liệu gửi lại; -1 với TCP (xem "TCP Retransmission" trong Wireshark). */
    final long retransmits;
    final boolean hashMatches;
    final String sha256;

    Result(String mode, long bytes, long nanos, long packets, long retransmits, boolean hashMatches, String sha256) {
        this.mode = mode;
        this.bytes = bytes;
        this.nanos = nanos;
        this.packets = packets;
        this.retransmits = retransmits;
        this.hashMatches = hashMatches;
        this.sha256 = sha256;
    }

    double seconds() {
        return nanos / 1e9;
    }

    double megabytesPerSecond() {
        return bytes / (1024.0 * 1024) / seconds();
    }
}
