package rda.client;

import rda.network.Message;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cửa sổ hiển thị màn hình Server và thu nhận sự kiện chuột, bàn phím.
 * Khung hình được vẽ co giãn giữ đúng tỷ lệ; tọa độ chuột được quy đổi về hệ quy chiếu của Server.
 */
public final class ViewerFrame extends JFrame implements RemoteClient.Listener {

    private final ViewerPanel panel = new ViewerPanel();
    private final AtomicBoolean repaintPending = new AtomicBoolean(false);
    private volatile BufferedImage latest;
    private volatile RemoteClient client;

    public ViewerFrame(String title) {
        super(title);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (client != null) client.close();
                dispose();
                System.exit(0);
            }
        });
        getContentPane().add(panel, BorderLayout.CENTER);
        setSize(1024, 640);
        setLocationRelativeTo(null);
    }

    public void attach(RemoteClient c) {
        this.client = c;
    }

    @Override
    public void onFrame(BufferedImage image) {
        latest = image;
        if (repaintPending.compareAndSet(false, true)) {
            SwingUtilities.invokeLater(() -> {
                repaintPending.set(false);
                panel.repaint();
            });
        }
    }

    @Override
    public void onDisconnected(String reason) {
        SwingUtilities.invokeLater(() -> {
            setTitle("Remote Desktop – đã ngắt kết nối: " + reason);
            JOptionPane.showMessageDialog(this, "Mất kết nối tới Server:\n" + reason,
                    "Ngắt kết nối", JOptionPane.WARNING_MESSAGE);
        });
    }

    private void send(Message m) {
        RemoteClient c = client;
        if (c == null) return;
        try {
            c.send(m);
        } catch (IOException ignored) {
            // Kết nối đứt, sự kiện này bị bỏ qua; onDisconnected sẽ báo cho người dùng.
        }
    }

    private final class ViewerPanel extends JPanel {
        // Vùng vẽ khung hình trong panel, dùng để quy đổi tọa độ chuột.
        private int dx, dy, dw, dh;

        ViewerPanel() {
            setBackground(Color.BLACK);
            setFocusable(true);
            setFocusTraversalKeysEnabled(false);
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) { event(e, Message.MouseAction.MOVE, 0); }

                @Override
                public void mouseDragged(MouseEvent e) { event(e, Message.MouseAction.MOVE, 0); }

                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    event(e, Message.MouseAction.PRESS, e.getButton());
                }

                @Override
                public void mouseReleased(MouseEvent e) { event(e, Message.MouseAction.RELEASE, e.getButton()); }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addKeyListener(new KeyAdapter() {
                @Override
                public void keyPressed(KeyEvent e) { key(e, Message.KeyAction.PRESS); }

                @Override
                public void keyReleased(KeyEvent e) { key(e, Message.KeyAction.RELEASE); }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            BufferedImage img = latest;
            if (img == null) return;
            double sx = (double) getWidth() / img.getWidth();
            double sy = (double) getHeight() / img.getHeight();
            double s = Math.min(sx, sy);
            dw = (int) (img.getWidth() * s);
            dh = (int) (img.getHeight() * s);
            dx = (getWidth() - dw) / 2;
            dy = (getHeight() - dh) / 2;
            g.drawImage(img, dx, dy, dw, dh, null);
        }

        private void event(MouseEvent e, Message.MouseAction action, int button) {
            BufferedImage img = latest;
            if (img == null || dw == 0 || dh == 0) return;
            int rx = clamp((int) ((e.getX() - dx) * (double) img.getWidth() / dw), img.getWidth() - 1);
            int ry = clamp((int) ((e.getY() - dy) * (double) img.getHeight() / dh), img.getHeight() - 1);
            send(new Message.Mouse(action, rx, ry, button));
        }

        private void key(KeyEvent e, Message.KeyAction action) {
            if (e.getKeyCode() == KeyEvent.VK_UNDEFINED) return;
            send(new Message.Key(action, e.getKeyCode()));
        }

        private int clamp(int v, int max) {
            return Math.max(0, Math.min(max, v));
        }
    }
}
