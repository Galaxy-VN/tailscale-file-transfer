package io.github.galaxyvn.bt03;

import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

/** Cửa sổ client: chọn tệp, chế độ truyền, chạy đo nhiều lần và ghi kết quả ra ketqua.csv. */
final class ClientWindow extends JFrame {

    private static final String TCP = "TCP";
    private static final String STOP_AND_WAIT = "UDP stop-and-wait";
    private static final String GO_BACK_N = "UDP cửa sổ trượt (Go-Back-N)";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Path CSV = Paths.get("ketqua.csv").toAbsolutePath();

    private final String host;
    private final JTextArea logArea = new JTextArea();
    private final JProgressBar progress = new JProgressBar(0, 1000);
    private final JComboBox<String> mode = new JComboBox<>(new String[] {TCP, STOP_AND_WAIT, GO_BACK_N});
    private final JSpinner window = new JSpinner(new SpinnerNumberModel(32, 1, 4096, 1));
    // 1200 byte dữ liệu + 13 byte đầu gói + 28 byte IP/UDP vẫn nằm dưới MTU 1280 của Tailscale, tránh phân mảnh IP.
    private final JSpinner chunk = new JSpinner(new SpinnerNumberModel(1200, 64, 60_000, 100));
    private final JSpinner timeout = new JSpinner(new SpinnerNumberModel(300, 10, 10_000, 50));
    private final JSpinner runs = new JSpinner(new SpinnerNumberModel(3, 1, 20, 1));
    private final JTextField note = new JTextField("0% mất gói");
    private final JLabel fileLabel = new JLabel("(chưa chọn tệp)");
    private final JButton send = new JButton("Gửi và đo");
    private Path file;

    ClientWindow(String host) {
        super("BT03 – Client → " + host);
        this.host = host;
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        progress.setStringPainted(true);

        JButton choose = new JButton("Chọn tệp…");
        choose.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser(file == null ? null : file.getParent().toFile());
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                File picked = chooser.getSelectedFile();
                file = picked.toPath();
                fileLabel.setText(picked.getName() + " (" + picked.length() / (1024 * 1024) + " MB)");
            }
        });
        mode.addActionListener(e -> syncMode());
        send.addActionListener(e -> start());
        syncMode();

        JPanel form = new JPanel(new GridLayout(0, 2, 8, 4));
        form.add(choose);
        form.add(fileLabel);
        form.add(new JLabel("Chế độ:"));
        form.add(mode);
        form.add(new JLabel("Kích thước cửa sổ (gói):"));
        form.add(window);
        form.add(new JLabel("Kích thước mảnh UDP (byte):"));
        form.add(chunk);
        form.add(new JLabel("Timeout gửi lại (ms):"));
        form.add(timeout);
        form.add(new JLabel("Số lần đo:"));
        form.add(runs);
        form.add(new JLabel("Ghi chú điều kiện đo:"));
        form.add(note);
        form.add(send);
        form.add(progress);

        add(form, BorderLayout.NORTH);
        add(new JScrollPane(logArea), BorderLayout.CENTER);
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(780, 560);
        setLocationByPlatform(true);
        log("Server: " + host + " – TCP " + Protocol.TCP_PORT + ", UDP " + Protocol.UDP_PORT
                + ", định danh " + Protocol.GROUP_ID);
        log("Kết quả đo được ghi thêm vào " + CSV);
    }

    private void syncMode() {
        Object selected = mode.getSelectedItem();
        boolean udp = !TCP.equals(selected);
        window.setEnabled(GO_BACK_N.equals(selected));
        chunk.setEnabled(udp);
        timeout.setEnabled(udp);
    }

    private void start() {
        if (file == null) {
            log("Hãy chọn tệp trước.");
            return;
        }
        String selected = (String) mode.getSelectedItem();
        int windowSize = STOP_AND_WAIT.equals(selected) ? 1 : (Integer) window.getValue();
        int chunkSize = (Integer) chunk.getValue();
        int timeoutMs = (Integer) timeout.getValue();
        int count = (Integer) runs.getValue();
        String condition = note.getText().trim();
        Path source = file;
        send.setEnabled(false);
        Protocol.daemon("transfer", () -> {
            try {
                log("Phân giải " + host + " → " + InetAddress.getByName(host).getHostAddress());
                double sumSeconds = 0;
                double sumSpeed = 0;
                long sumRetransmits = 0;
                for (int i = 1; i <= count; i++) {
                    Protocol.Progress bar = this::progress;
                    Result r = TCP.equals(selected)
                            ? TcpTransfer.send(host, source, bar)
                            : UdpSender.send(host, source, windowSize, chunkSize, timeoutMs, bar, this::log);
                    sumSeconds += r.seconds();
                    sumSpeed += r.megabytesPerSecond();
                    sumRetransmits += Math.max(0, r.retransmits);
                    log(String.format(Locale.ROOT, "Lần %d/%d %s: %.3f s, %.3f MB/s, gói gửi %s, gửi lại %s, SHA-256 %s",
                            i, count, r.mode, r.seconds(), r.megabytesPerSecond(), count(r.packets),
                            count(r.retransmits), r.hashMatches ? "khớp" : "KHÔNG KHỚP"));
                    append(r, windowSize, chunkSize, timeoutMs, condition, source);
                }
                log(String.format(Locale.ROOT, "Trung bình %d lần: %.3f s, %.3f MB/s%s", count, sumSeconds / count,
                        sumSpeed / count, TCP.equals(selected) ? "" : ", gửi lại " + sumRetransmits / count + " gói"));
            } catch (IOException e) {
                log("Lỗi: " + e.getMessage());
            } finally {
                SwingUtilities.invokeLater(() -> send.setEnabled(true));
            }
        });
    }

    private static String count(long value) {
        return value < 0 ? "n/a" : String.valueOf(value);
    }

    /** Ghi một dòng kết quả vào ketqua.csv để giảng viên đối chiếu khi chạy lại lúc demo. */
    private void append(Result r, int windowSize, int chunkSize, int timeoutMs, String condition, Path source)
            throws IOException {
        boolean fresh = !Files.exists(CSV);
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(CSV, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND))) {
            if (fresh) {
                out.println("thoi_diem,che_do,dieu_kien,tep,kich_thuoc_byte,cua_so,manh_byte,timeout_ms,"
                        + "thoi_gian_s,thong_luong_MBps,so_goi_gui,so_goi_gui_lai,sha256_khop");
            }
            boolean tcp = "TCP".equals(r.mode);
            out.println(String.join(",", LocalDateTime.now().withNano(0).toString(), r.mode, clean(condition),
                    clean(source.getFileName().toString()), String.valueOf(r.bytes),
                    tcp ? "" : String.valueOf(windowSize), tcp ? "" : String.valueOf(chunkSize),
                    tcp ? "" : String.valueOf(timeoutMs),
                    String.format(Locale.ROOT, "%.3f", r.seconds()),
                    String.format(Locale.ROOT, "%.3f", r.megabytesPerSecond()),
                    count(r.packets), count(r.retransmits), String.valueOf(r.hashMatches)));
        }
    }

    private static String clean(String text) {
        return text.replace(',', ';').replace('\n', ' ');
    }

    private long lastPermille = -1;

    private void progress(long done, long total) {
        long permille = total == 0 ? 1000 : done * 1000 / total;
        if (permille != lastPermille) { // chỉ cập nhật giao diện khi phần nghìn thay đổi
            lastPermille = permille;
            SwingUtilities.invokeLater(() -> progress.setValue((int) permille));
        }
    }

    /** Gọi được từ mọi luồng. */
    private void log(String line) {
        String text = LocalTime.now().format(TIME) + "  " + line + "\n";
        SwingUtilities.invokeLater(() -> logArea.append(text));
    }
}
