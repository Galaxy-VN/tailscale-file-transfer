package io.github.galaxyvn.bt03;

import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.swing.ButtonGroup;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;

/**
 * BT03 – Truyền tệp: TCP so với UDP tin cậy. Máy được chia sẻ qua Tailscale (may-a) chạy server và
 * nhận tệp; máy được chia sẻ tới (may-b) chạy client, kết nối bằng tên MagicDNS và gửi tệp lên.
 * <p>
 * Không có tham số thì mở hộp thoại; có tham số thì bỏ qua hộp thoại:
 * {@code server <ip-tailscale-cua-may-nay>} hoặc {@code client <ten-mien-server>}.
 */
public final class FileTransferApp {

    private static final String IP_REJECTED = "Đề yêu cầu kết nối bằng tên miền, không gõ IP.\n"
            + "Dùng tên MagicDNS của server (xem bằng lệnh: tailscale status).";

    private FileTransferApp() {
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ignored) {
                // Giao diện mặc định cũng dùng được.
            }
            boolean fromArgs = args.length == 2 && (args[0].equals("server") || args[0].equals("client"));
            start(fromArgs ? args[0].equals("server") : null, fromArgs ? args[1] : null);
        });
    }

    private static void start(Boolean server, String address) {
        while (true) {
            if (server == null) {
                Object[] choice = ask();
                if (choice == null) {
                    return;
                }
                server = (Boolean) choice[0];
                address = (String) choice[1];
            }
            if (!server) {
                if (Protocol.isIpLiteral(address)) { // tham số dòng lệnh không qua kiểm tra của hộp thoại
                    JOptionPane.showMessageDialog(null, IP_REJECTED, "BT03", JOptionPane.ERROR_MESSAGE);
                    server = null;
                    continue;
                }
                new ClientWindow(address).setVisible(true);
                return;
            }
            Path received = Paths.get("received").toAbsolutePath();
            try {
                new ServerWindow(address, received).setVisible(true);
                return;
            } catch (IOException e) {
                JOptionPane.showMessageDialog(null, "Không mở được cổng " + Protocol.TCP_PORT + "/" + Protocol.UDP_PORT
                        + " trên " + address + ":\n" + e.getMessage(), "BT03", JOptionPane.ERROR_MESSAGE);
                server = null;
            }
        }
    }

    /** Trả về {Boolean server, String địa chỉ} hoặc null khi người dùng hủy. */
    private static Object[] ask() {
        JRadioButton server = new JRadioButton("Server – nhận tệp (máy được chia sẻ, ví dụ may-a)");
        JRadioButton client = new JRadioButton("Client – gửi tệp (ví dụ may-b)");
        ButtonGroup roles = new ButtonGroup();
        roles.add(server);
        roles.add(client);
        JLabel label = new JLabel();
        JTextField address = new JTextField(Protocol.tailscaleIPv4());
        Runnable sync = () -> label.setText(server.isSelected()
                ? "IP Tailscale của máy này:" : "Tên miền của server (MagicDNS, ví dụ may-a.ten-tailnet.ts.net):");
        server.addActionListener(e -> {
            sync.run();
            address.setText(Protocol.tailscaleIPv4());
        });
        client.addActionListener(e -> {
            sync.run();
            address.setText("");
        });
        server.setSelected(true);
        sync.run();

        JPanel form = new JPanel(new GridLayout(0, 1, 0, 4));
        form.add(server);
        form.add(client);
        form.add(label);
        form.add(address);
        form.add(new JLabel("Nhóm 03: TCP " + Protocol.TCP_PORT + ", UDP " + Protocol.UDP_PORT
                + ", định danh gói " + Protocol.GROUP_ID));
        while (true) {
            int choice = JOptionPane.showConfirmDialog(null, form, "BT03 – Kết nối",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (choice != JOptionPane.OK_OPTION) {
                return null;
            }
            String value = address.getText().trim();
            if (value.isEmpty()) {
                JOptionPane.showMessageDialog(null, "Hãy nhập địa chỉ.", "BT03", JOptionPane.ERROR_MESSAGE);
            } else if (client.isSelected() && Protocol.isIpLiteral(value)) {
                JOptionPane.showMessageDialog(null, IP_REJECTED, "BT03", JOptionPane.ERROR_MESSAGE);
            } else {
                return new Object[] {server.isSelected(), value};
            }
        }
    }
}
