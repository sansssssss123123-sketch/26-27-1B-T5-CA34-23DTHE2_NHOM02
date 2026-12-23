package bt03tcpnhom02;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/** Điểm bắt đầu ứng dụng BT03 TCP/UDP - Nhóm 02. */
public class Main {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // Su dung giao dien mac dinh neu look-and-feel he thong khong kha dung.
            }
            new MainFrame().setVisible(true);
        });
    }
}
