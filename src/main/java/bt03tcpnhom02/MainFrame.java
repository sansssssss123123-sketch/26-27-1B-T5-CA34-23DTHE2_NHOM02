package bt03tcpnhom02;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicLong;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.JOptionPane;

/** Swing front end for the team's TCP, UDP Stop-and-Wait, Go-Back-N and Selective Repeat transfer modes. */
public final class MainFrame extends JFrame {
    private static final Color INK = new Color(28, 38, 58);
    private static final Color MUTED = new Color(101, 115, 138);
    private static final Color ACCENT = new Color(39, 92, 170);
    private static final Color CANVAS = new Color(245, 247, 251);

    private final TcpClientService tcpClient = new TcpClientService();
    private final TcpServerService tcpServer = new TcpServerService();
    private final UdpTransferService udpServer = new UdpTransferService();
    private final JTextField hostField = new JTextField("localhost", 18);
    private final JTextField tcpPortField = new JTextField("6020", 7);
    private final JTextField udpPortField = new JTextField("6021", 7);
    private final JTextField fileField = new JTextField();
    private final JTextField receiveDirField = new JTextField("received", 18);
    private final JComboBox<String> protocolBox = new JComboBox<>(new String[]{
        "TCP - xác nhận SHA-256", "UDP - Stop-and-Wait", "UDP - Go-Back-N", "UDP - Selective Repeat"});
    private final JTextField receiveTcpPort = new JTextField("6020", 7);
    private final JTextField receiveUdpPort = new JTextField("6021", 7);
    private final JLabel receiverStatus = new JLabel();
    private final JButton folderButton = new JButton("Chọn thư mục…");
    private final JButton browse = new JButton("Chọn file…");
    private final SpinnerNumberModel gbnWindow = new SpinnerNumberModel(16, 2, 64, 1);
    private final SpinnerNumberModel stopWindow = new SpinnerNumberModel(1, 1, 1, 1);
    private final JSpinner windowSpinner = new JSpinner(gbnWindow);
    private final JSpinner lossSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 100, 5));
    private final JProgressBar progressBar = new JProgressBar(0, 1000);
    private final JLabel statusLabel = new JLabel("Sẵn sàng", SwingConstants.LEFT);
    private final JLabel metricsLabel = new JLabel("Chọn file để bắt đầu.");
    private final JTextArea logArea = new JTextArea();
    private final JButton sendButton = new JButton("Gửi file");
    private final JButton tcpStartButton = new JButton("Chạy TCP receiver");
    private final JButton tcpStopButton = new JButton("Dừng TCP");
    private final JButton udpStartButton = new JButton("Chạy UDP receiver");
    private final JButton udpStopButton = new JButton("Dừng UDP");
    private final AtomicLong sentBytes = new AtomicLong();
    private final AtomicLong totalBytes = new AtomicLong();
    private final AtomicLong sampleBytes = new AtomicLong();
    private volatile String workerStatus = "Sẵn sàng";
    private long sampleTimeNanos = System.nanoTime();
    private final Timer uiTimer;

    public MainFrame() {
        super("G021 · Truyền file qua mạng");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        buildUi();
        pack();
        setMinimumSize(new Dimension(760, getHeight()));
        setSize(880, Math.max(680, getHeight()));
        setLocationRelativeTo(null);
        bindActions();
        updateReceiverControls();
        updateProtocolControls();
        uiTimer = new Timer(250, event -> refreshTransferMetrics());
        uiTimer.start();
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent event) {
                uiTimer.stop();
                tcpServer.stop();
                udpServer.close();
            }
        });
    }

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBorder(BorderFactory.createEmptyBorder(20, 24, 20, 24));
        root.setBackground(CANVAS);
        setContentPane(root);
        JPanel heading = new JPanel(new BorderLayout(8, 4));
        heading.setOpaque(false);
        JLabel title = new JLabel("Truyền file qua mạng");
        title.setFont(new Font("SansSerif", Font.BOLD, 25));
        title.setForeground(INK);
        JLabel subtitle = new JLabel("TCP · UDP Stop-and-Wait · UDP Go-Back-N · UDP Selective Repeat");
        subtitle.setFont(new Font("SansSerif", Font.PLAIN, 13));
        subtitle.setForeground(MUTED);
        JPanel titles = new JPanel(new BorderLayout(0, 4));
        titles.setOpaque(false);
        titles.add(title, BorderLayout.NORTH);
        titles.add(subtitle, BorderLayout.SOUTH);
        JLabel badge = new JLabel(" NHÓM 02 · G021 ");
        badge.setOpaque(true);
        badge.setBackground(new Color(228, 237, 251));
        badge.setForeground(ACCENT);
        badge.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        heading.add(titles, BorderLayout.WEST);
        heading.add(badge, BorderLayout.EAST);
        root.add(heading, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(new Font("SansSerif", Font.BOLD, 13));
        tabs.addTab("Gửi file", buildSenderPanel());
        tabs.addTab("Nhận file", buildReceiverPanel());
        root.add(tabs, BorderLayout.CENTER);
        root.add(buildLogPanel(), BorderLayout.SOUTH);
    }

    private JPanel buildSenderPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 14));
        panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createEmptyBorder(18, 18, 16, 18));
        JPanel fields = card(new GridBagLayout());
        GridBagConstraints c = constraints();
        hostField.setToolTipText("Nhập tên máy trong VPN, tên miền hoặc bí danh trong hosts. Dùng localhost để thử cùng máy.");
        addField(fields, c, 0, "Tên máy chủ", hostField);
        addField(fields, c, 1, "Giao thức", protocolBox);
        addField(fields, c, 2, "Cổng TCP", tcpPortField);
        addField(fields, c, 3, "Cổng UDP", udpPortField);
        addField(fields, c, 4, "Kích thước cửa sổ", windowSpinner);
        c.gridx = 0; c.gridy = 5; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        fields.add(new JLabel("File cần gửi"), c);
        JPanel picker = new JPanel(new BorderLayout(8, 0)); picker.setOpaque(false);
        picker.add(fileField, BorderLayout.CENTER);
        browse.addActionListener(event -> chooseFile());
        picker.add(browse, BorderLayout.EAST);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        fields.add(picker, c);

        JPanel transfer = card(new BorderLayout(0, 11));
        progressBar.setStringPainted(true);
        progressBar.setValue(0);
        statusLabel.setForeground(INK);
        metricsLabel.setForeground(MUTED);
        JPanel details = new JPanel(new BorderLayout(0, 6)); details.setOpaque(false);
        details.add(statusLabel, BorderLayout.NORTH);
        details.add(progressBar, BorderLayout.CENTER);
        details.add(metricsLabel, BorderLayout.SOUTH);
        sendButton.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        sendButton.setFont(new Font("SansSerif", Font.BOLD, 13));
        sendButton.setForeground(Color.WHITE);
        sendButton.setBackground(ACCENT);
        sendButton.setFocusPainted(false);
        sendButton.setBorder(BorderFactory.createEmptyBorder(10, 18, 10, 18));
        transfer.add(details, BorderLayout.CENTER);
        transfer.add(sendButton, BorderLayout.SOUTH);
        panel.add(fields, BorderLayout.NORTH);
        panel.add(transfer, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildReceiverPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 14));
        panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createEmptyBorder(18, 18, 16, 18));
        JPanel receiver = card(new GridBagLayout());
        GridBagConstraints c = constraints();
        JPanel folder = new JPanel(new BorderLayout(8, 0));
        folder.setOpaque(false);
        folder.add(receiveDirField, BorderLayout.CENTER);
        folder.add(folderButton, BorderLayout.EAST);
        addField(receiver, c, 0, "Thư mục nhận", folder);
        addField(receiver, c, 1, "Cổng TCP", receiveTcpPort);
        addField(receiver, c, 2, "Cổng UDP", receiveUdpPort);
        addField(receiver, c, 3, "Mất gói UDP (%)", lossSpinner);
        JLabel note = new JLabel("Tỉ lệ mất gói được mô phỏng tại UDP receiver; TCP không bị thay đổi.");
        note.setForeground(MUTED);
        c.gridx = 1; c.gridy = 4; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        receiver.add(note, c);
        JPanel actions = new JPanel(new GridBagLayout()); actions.setOpaque(false);
        GridBagConstraints b = constraints();
        b.gridx = 0; b.gridy = 0; b.weightx = 1; b.fill = GridBagConstraints.HORIZONTAL;
        actions.add(tcpStartButton, b);
        b.gridx = 1; actions.add(tcpStopButton, b);
        b.gridx = 0; b.gridy = 1; actions.add(udpStartButton, b);
        b.gridx = 1; actions.add(udpStopButton, b);
        JPanel info = card(new BorderLayout(0, 6));
        JLabel heading = new JLabel("Trạng thái máy nhận");
        heading.setFont(new Font("SansSerif", Font.BOLD, 15));
        heading.setForeground(INK);
        receiverStatus.setForeground(MUTED);
        info.add(heading, BorderLayout.NORTH);
        info.add(receiverStatus, BorderLayout.CENTER);
        JPanel center = new JPanel(new BorderLayout(0, 14)); center.setOpaque(false);
        center.add(actions, BorderLayout.NORTH);
        center.add(info, BorderLayout.CENTER);
        panel.add(receiver, BorderLayout.NORTH);
        panel.add(center, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildLogPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 7));
        panel.setOpaque(false);
        JLabel label = new JLabel("NHẬT KÝ");
        label.setFont(new Font("SansSerif", Font.BOLD, 11));
        label.setForeground(MUTED);
        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        logArea.setRows(5);
        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(BorderFactory.createLineBorder(new Color(224, 229, 238)));
        JPanel toolbar = new JPanel(new BorderLayout());
        toolbar.setOpaque(false);
        toolbar.add(label, BorderLayout.WEST);
        JButton saveLog = new JButton("Lưu nhật ký…");
        saveLog.addActionListener(event -> saveLog());
        toolbar.add(saveLog, BorderLayout.EAST);
        panel.add(toolbar, BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    private static JPanel card(java.awt.LayoutManager layout) {
        JPanel panel = new JPanel(layout);
        panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(224, 229, 238)),
                BorderFactory.createEmptyBorder(14, 14, 14, 14)));
        return panel;
    }

    private static GridBagConstraints constraints() {
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 5, 5, 8);
        c.anchor = GridBagConstraints.WEST;
        return c;
    }

    private static void addField(JPanel panel, GridBagConstraints c, int row,
                                 String label, java.awt.Component input) {
        c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        panel.add(new JLabel(label), c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        panel.add(input, c);
    }

    private void bindActions() {
        protocolBox.addActionListener(event -> updateProtocolControls());
        sendButton.addActionListener(event -> sendFile());
        tcpStartButton.addActionListener(event -> startTcpReceiver());
        tcpStopButton.addActionListener(event -> {
            tcpServer.stop();
            updateReceiverControls();
        });
        folderButton.addActionListener(event -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle("Chọn thư mục nhận file");
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                receiveDirField.setText(chooser.getSelectedFile().getAbsolutePath());
            }
        });
        udpStartButton.addActionListener(event -> startUdpReceiver());
        udpStopButton.addActionListener(event -> {
            udpServer.close();
            updateReceiverControls();
            appendLog("UDP receiver đã dừng.");
        });
    }

    private void updateProtocolControls() {
        int protocol = protocolBox.getSelectedIndex();
        boolean isSlidingWindow = protocol == 2 || protocol == 3;
        tcpPortField.setEnabled(protocol == 0);
        udpPortField.setEnabled(protocol != 0);
        windowSpinner.setEnabled(isSlidingWindow);
        windowSpinner.setModel(protocol == 1 ? stopWindow : gbnWindow);
    }

    private void saveLog() {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File("G021-log.txt"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path path = chooser.getSelectedFile().toPath();
        if (java.nio.file.Files.exists(path) && JOptionPane.showConfirmDialog(this,
                "Ghi đè file đã có?", "Lưu nhật ký", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        try {
            java.nio.file.Files.writeString(path, logArea.getText());
            appendLog("Đã lưu nhật ký: " + path);
        } catch (java.io.IOException ex) { appendLog("Lỗi lưu nhật ký: " + rootMessage(ex)); }
    }

    private void setSending(boolean sending) {
        sendButton.setEnabled(!sending);
        browse.setEnabled(!sending);
        fileField.setEnabled(!sending);
        hostField.setEnabled(!sending);
        protocolBox.setEnabled(!sending);
        if (sending) {
            tcpPortField.setEnabled(false);
            udpPortField.setEnabled(false);
            windowSpinner.setEnabled(false);
        } else updateProtocolControls();
    }

    private static int readPort(JTextField field) {
        try {
            int port = Integer.parseInt(field.getText().trim());
            if (port >= 1 && port <= 65535) return port;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("Cổng phải là số từ 1 đến 65535.");
    }

    private void updateReceiverControls() {
        boolean tcp = tcpServer.isRunning();
        int port = udpServer.getLocalPort();
        boolean udp = port > 0;
        receiveTcpPort.setEnabled(!tcp);
        receiveUdpPort.setEnabled(!udp);
        tcpStartButton.setEnabled(!tcp);
        tcpStopButton.setEnabled(tcp);
        udpStartButton.setEnabled(!udp);
        udpStopButton.setEnabled(udp);
        lossSpinner.setEnabled(!udp);
        folderButton.setEnabled(!tcp && !udp);
        receiveDirField.setEnabled(!tcp && !udp);
        receiverStatus.setText("TCP: " + (tcp ? "đang nghe cổng " + receiveTcpPort.getText().trim() : "đã dừng")
                + "     ·     UDP: " + (udp ? "đang nghe cổng " + port + " (mất " + lossSpinner.getValue() + "%)" : "đã dừng"));
    }

    private void chooseFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Chọn file để gửi");
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            Path file = chooser.getSelectedFile().toPath();
            fileField.setText(file.toAbsolutePath().normalize().toString());
            try {
                metricsLabel.setText(String.format("%s  ·  %s", file.getFileName(), formatBytes(java.nio.file.Files.size(file))));
            } catch (java.io.IOException ex) { metricsLabel.setText(file.getFileName().toString()); }
        }
    }

    private void sendFile() {
        String host = hostField.getText().trim();
        String fileText = fileField.getText().trim();
        int protocol = protocolBox.getSelectedIndex();
        if (host.isEmpty() || fileText.isEmpty()) { appendLog("Nhập máy chủ và chọn file trước khi gửi."); return; }
        if (host.contains(":") || host.matches("[0-9.]+")) {
            appendLog("Hãy nhập tên máy chủ thay cho địa chỉ IP. Dùng localhost để thử cùng máy.");
            hostField.requestFocusInWindow();
            return;
        }
        final int port;
        final Path file;
        final boolean isSlidingWindow = protocol == 2 || protocol == 3;
        try {
            port = readPort(protocol == 0 ? tcpPortField : udpPortField);
            file = Paths.get(fileText);
            if (isSlidingWindow) windowSpinner.commitEdit();
        } catch (java.text.ParseException ex) { appendLog("Kích thước cửa sổ phải từ 2 đến 64."); return; }
        catch (IllegalArgumentException ex) { appendLog(ex.getMessage()); return; }
        if (!java.nio.file.Files.isRegularFile(file) || !java.nio.file.Files.isReadable(file)) {
            appendLog("Không đọc được file đã chọn."); return;
        }
        int window = protocol == 1 ? 1 : (isSlidingWindow ? ((Number) windowSpinner.getValue()).intValue() : 0);
        final UdpTransferService.UdpMode udpMode = protocol == 1
                ? UdpTransferService.UdpMode.STOP_AND_WAIT
                : (protocol == 2 ? UdpTransferService.UdpMode.GO_BACK_N
                : (protocol == 3 ? UdpTransferService.UdpMode.SELECTIVE_REPEAT : null));
        final long fileSize;
        try { fileSize = java.nio.file.Files.size(file); }
        catch (java.io.IOException ex) { appendLog("Không đọc được kích thước file: " + ex.getMessage()); return; }
        sentBytes.set(0); totalBytes.set(fileSize); sampleBytes.set(0);
        sampleTimeNanos = System.nanoTime();
        progressBar.setValue(0); progressBar.setString("0%");
        workerStatus = "Đang chuẩn bị truyền…";
        statusLabel.setText(workerStatus);
        metricsLabel.setText(formatBytes(totalBytes.get()) + "  ·  đang kết nối…");
        setSending(true);
        appendLog("Bắt đầu gửi " + file.getFileName() + " qua " + protocolBox.getSelectedItem()
                + (isSlidingWindow ? " (window=" + window + ")" : "") + " tới " + host + ":" + port);
        SwingWorker<TransferOutcome, Void> worker = new SwingWorker<TransferOutcome, Void>() {
            @Override protected TransferOutcome doInBackground() throws Exception {
                TcpClientService.ProgressListener listener = new TcpClientService.ProgressListener() {
                    @Override public void onStatus(String status) { workerStatus = status; }
                    @Override public void onProgress(long bytes, long total) {
                        sentBytes.set(bytes); totalBytes.set(total);
                    }
                };
                if (protocol == 0) {
                    return new TransferOutcome(tcpClient.sendFile(host, port, file, listener), null);
                }
                UdpTransferService.UdpTransferStats stats = UdpTransferService.sendFileWithStats(
                        host, port, file, udpMode, window, listener);
                return new TransferOutcome(stats.getResult(), stats);
            }
            @Override protected void done() {
                refreshTransferMetrics();
                try {
                    TransferOutcome outcome = get();
                    TcpClientService.TransferResult result = outcome.result;
                    if (result.isSuccess()) {
                        progressBar.setValue(1000);
                        progressBar.setString("100%");
                    }
                    workerStatus = result.isSuccess() ? "Truyền file thành công" : "Truyền file thất bại";
                    statusLabel.setText(workerStatus);
                    metricsLabel.setText(String.format("%s  ·  %.2f MiB/s  ·  %.2f giây",
                            formatBytes(result.getFileSize()), result.getThroughputMBps(), result.getElapsedSeconds()));
                    appendLog(workerStatus + ": " + result.getMessage());
                    appendLog(metricsLabel.getText());
                    if (outcome.udpStats != null) {
                        UdpTransferService.UdpTransferStats s = outcome.udpStats;
                        appendLog(String.format("Thống kê UDP (%s, window=%d): chunks=%d, đã gửi=%d, gửi lại=%d, timeout=%d, ACK trùng=%d",
                                s.getMode().getDisplayName(), s.getWindowSize(), s.getTotalChunks(),
                                s.getPacketsSent(), s.getRetransmissions(), s.getTimeouts(), s.getDuplicateAcks()));
                    }
                    appendLog("SHA-256 gửi: " + result.getClientSha256());
                    appendLog("SHA-256 nhận: " + result.getServerSha256()
                            + (result.isHashesMatch() ? "  ✓ khớp" : "  ✗ không khớp"));
                } catch (Exception ex) {
                    workerStatus = "Truyền file thất bại";
                    statusLabel.setText(workerStatus);
                    metricsLabel.setText(formatBytes(sentBytes.get()) + " / " + formatBytes(totalBytes.get()));
                    appendLog("Lỗi gửi file: " + rootMessage(ex));
                } finally {
                    setSending(false);
                }
            }
        };
        worker.execute();
    }

    private void startTcpReceiver() {
        try {
            int port = readPort(receiveTcpPort);
            Path directory = Paths.get(receiveDirField.getText().trim().isEmpty() ? "received" : receiveDirField.getText().trim());
            tcpServer.start(port, directory, this::appendLog);
            updateReceiverControls();
        } catch (Exception ex) { appendLog("Không chạy được TCP receiver: " + rootMessage(ex)); }
    }

    private void startUdpReceiver() {
        try {
            int port = readPort(receiveUdpPort);
            lossSpinner.commitEdit();
            int loss = ((Number) lossSpinner.getValue()).intValue();
            Path directory = Paths.get(receiveDirField.getText().trim().isEmpty() ? "received" : receiveDirField.getText().trim());
            udpServer.start(port, directory, loss, this::appendLog);
            updateReceiverControls();
        } catch (Exception ex) { appendLog("Không chạy được UDP receiver: " + rootMessage(ex)); }
    }

    private void refreshTransferMetrics() {
        if (sendButton.isEnabled()) return;
        long sent = sentBytes.get();
        long total = totalBytes.get();
        int percent = total <= 0 ? 0 : (int) Math.min(1000, sent * 1000 / total);
        progressBar.setValue(percent);
        progressBar.setString(String.format("%.1f%%", percent / 10.0));
        statusLabel.setText(workerStatus);
        long now = System.nanoTime();
        long previous = sampleBytes.getAndSet(sent);
        double seconds = (now - sampleTimeNanos) / 1_000_000_000.0;
        double rate = seconds > 0 ? (sent - previous) / (1024.0 * 1024.0) / seconds : 0;
        sampleTimeNanos = now;
        metricsLabel.setText(formatBytes(sent) + " / " + formatBytes(total)
                + String.format("  ·  %.2f MiB/s tức thời", Math.max(0, rate)));
    }

    private void appendLog(String message) {
        SwingUtilities.invokeLater(() -> {
            String prefix = message.startsWith("[") ? "" : "[" + java.time.LocalTime.now().withNano(0) + "] ";
            logArea.append(prefix + message + "\n");
            int excess = logArea.getDocument().getLength() - 16000;
            if (excess > 0) try { logArea.getDocument().remove(0, excess); }
            catch (javax.swing.text.BadLocationException ignored) { }
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    private static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) return String.format("%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0));
        if (bytes >= 1024L * 1024L) return String.format("%.2f MiB", bytes / (1024.0 * 1024.0));
        if (bytes >= 1024L) return String.format("%.1f KiB", bytes / 1024.0);
        return bytes + " B";
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }

    private static final class TransferOutcome {
        private final TcpClientService.TransferResult result;
        private final UdpTransferService.UdpTransferStats udpStats;

        private TransferOutcome(TcpClientService.TransferResult result,
                                UdpTransferService.UdpTransferStats udpStats) {
            this.result = result;
            this.udpStats = udpStats;
        }
    }
}
