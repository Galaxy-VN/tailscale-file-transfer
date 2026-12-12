package io.github.galaxyvn.bt03;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

/** Cửa sổ server: nhận tệp qua TCP 6030 và UDP 6031, có công tắc giả lập mất gói bên nhận. */
final class ServerWindow extends JFrame {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final JTextArea logArea = new JTextArea();

    ServerWindow(String bindAddress, Path received) throws IOException {
        super("BT03 – Server " + bindAddress);
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));

        UdpReceiver udp = new UdpReceiver(bindAddress, received, this::log);
        TcpTransfer.serve(bindAddress, received, this::log);
        udp.start();

        JCheckBox loss = new JCheckBox("Giả lập mất gói UDP bên nhận (kiểm thử gửi lại):");
        JSpinner percent = new JSpinner(new SpinnerNumberModel(Protocol.GROUP_LOSS * 100, 0.0, 90.0, 1.0));
        Runnable apply = () -> {
            double rate = loss.isSelected() ? ((Number) percent.getValue()).doubleValue() / 100 : 0;
            udp.setDropRate(rate);
            log(rate > 0 ? "Bật giả lập mất gói " + percent.getValue() + "%" : "Tắt giả lập mất gói");
        };
        loss.addActionListener(e -> apply.run());
        percent.addChangeListener(e -> {
            if (loss.isSelected()) {
                apply.run();
            }
        });

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(loss);
        top.add(percent);
        top.add(new JLabel("%"));

        add(top, BorderLayout.NORTH);
        add(new JScrollPane(logArea), BorderLayout.CENTER);
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(760, 460);
        setLocationByPlatform(true);

        log("Đang chờ tại " + bindAddress + " – TCP " + Protocol.TCP_PORT + ", UDP " + Protocol.UDP_PORT
                + ", định danh " + Protocol.GROUP_ID);
        log("Tệp nhận được lưu tại " + received);
    }

    /** Gọi được từ mọi luồng. */
    private void log(String line) {
        String text = LocalTime.now().format(TIME) + "  " + line + "\n";
        SwingUtilities.invokeLater(() -> logArea.append(text));
    }
}
