package bt03tcpnhom02;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Locale;
import java.util.Scanner;

/**
 * CLI runner and benchmark helper for UDP Sliding Window (Go-Back-N & Selective Repeat)
 * on G021 (default UDP port 6021). Logs measurements to CSV for report comparison.
 *
 * Usage:
 *   recv  <outputDir> <port> <lossPercent>
 *   send  <gbn|sr|sw> <windowSize> <file> <host> <port> [lossPercentLabel] [csvPath]
 *   bench <fileSizeBytes> <lossPercent> <windowsCsv> <repeats> <csvPath>
 */
public final class SlidingWindowCli {
    private static final String CSV_HEADER =
            "timestamp,protocol,window_size,file_size_bytes,loss_percent,elapsed_s,"
                    + "throughput_mib_s,total_chunks,packets_sent,retransmissions,timeouts,"
                    + "duplicate_acks,sha256_match,status";
    private static final DateTimeFormatter TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private SlidingWindowCli() { }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            printUsage();
            System.exit(1);
        }
        String command = args[0].toLowerCase(Locale.ROOT);
        switch (command) {
            case "recv":
                runReceiver(args);
                break;
            case "send":
                runSender(args);
                break;
            case "bench":
                runBenchmark(args);
                break;
            default:
                printUsage();
                System.exit(1);
        }
    }

    private static void runReceiver(String[] args) throws IOException {
        Path outputDir = Paths.get(args.length > 1 ? args[1] : "received");
        int port = args.length > 2 ? Integer.parseInt(args[2]) : UdpTransferService.UDP_PORT;
        int lossPercent = args.length > 3 ? Integer.parseInt(args[3]) : 0;

        try (UdpTransferService receiver = new UdpTransferService()) {
            receiver.start(port, outputDir, lossPercent, System.out::println);
            System.out.println("Nhan Enter de dung UDP receiver...");
            new Scanner(System.in, StandardCharsets.UTF_8).nextLine();
        }
    }

    private static void runSender(String[] args) throws IOException {
        if (args.length < 6) {
            printUsage();
            System.exit(1);
        }
        UdpTransferService.UdpMode mode = parseMode(args[1]);
        int windowSize = Integer.parseInt(args[2]);
        Path file = Paths.get(args[3]);
        String host = args[4];
        int port = Integer.parseInt(args[5]);
        String lossLabel = args.length > 6 ? args[6] : "unknown";
        Path csvPath = args.length > 7 ? Paths.get(args[7]) : null;

        UdpTransferService.UdpTransferStats stats = UdpTransferService.sendFileWithStats(
                host, port, file, mode, windowSize,
                new TcpClientService.ProgressListener() {
                    private long lastPct = -1;

                    @Override public void onStatus(String status) {
                        System.out.println("[STATUS] " + status);
                    }

                    @Override public void onProgress(long sent, long total) {
                        long pct = total <= 0 ? 100 : (sent * 100L / total);
                        if (pct >= lastPct + 10 || pct == 100) {
                            lastPct = pct;
                            System.out.printf("  Tien do: %d%% (%d/%d byte)%n", pct, sent, total);
                        }
                    }
                });

        printStats(stats, lossLabel);
        if (csvPath != null) {
            appendCsv(csvPath, stats, lossLabel);
            System.out.println("Da ghi ket qua CSV: " + csvPath.toAbsolutePath());
        }
        if (!stats.getResult().isSuccess()) {
            System.exit(2);
        }
    }

    private static void runBenchmark(String[] args) throws Exception {
        long fileSize = args.length > 1 ? Long.parseLong(args[1]) : 1024L * 1024L;
        int lossPercent = args.length > 2 ? Integer.parseInt(args[2]) : 15;
        String windowsCsv = args.length > 3 ? args[3] : "4,8,16,32";
        int repeats = args.length > 4 ? Integer.parseInt(args[4]) : 1;
        Path csvPath = Paths.get(args.length > 5 ? args[5] : "results_sliding_window.csv");

        if (fileSize < 0 || lossPercent < 0 || lossPercent > 100 || repeats < 1) {
            throw new IllegalArgumentException("Tham so bench khong hop le.");
        }

        String[] windowTokens = windowsCsv.split(",");
        int[] windows = new int[windowTokens.length];
        for (int i = 0; i < windowTokens.length; i++) {
            windows[i] = Integer.parseInt(windowTokens[i].trim());
            if (windows[i] < 1 || windows[i] > UdpTransferService.MAX_WINDOW) {
                throw new IllegalArgumentException("Window phai tu 1 den " + UdpTransferService.MAX_WINDOW);
            }
        }

        Path tempRoot = Files.createTempDirectory("bt03-sw-bench-");
        try {
            Path sampleFile = tempRoot.resolve("bench-payload.bin");
            createDeterministicFile(sampleFile, fileSize);
            UdpTransferService.UdpMode[] modes = {
                UdpTransferService.UdpMode.GO_BACK_N,
                UdpTransferService.UdpMode.SELECTIVE_REPEAT
            };

            System.out.printf("Benchmark loopback: size=%d byte, loss=%d%%, windows=%s, repeats=%d%n",
                    fileSize, lossPercent, windowsCsv, repeats);

            for (int trial = 1; trial <= repeats; trial++) {
                for (int window : windows) {
                    for (UdpTransferService.UdpMode mode : modes) {
                        Path dest = tempRoot.resolve(
                                "out-" + trial + "-" + mode.name() + "-w" + window);
                        Files.createDirectories(dest);
                        try (UdpTransferService receiver = new UdpTransferService(1000L + trial * 17L + window)) {
                            receiver.start(0, dest, lossPercent, ignored -> { });
                            int port = receiver.getLocalPort();
                            UdpTransferService.UdpTransferStats stats = UdpTransferService.sendFileWithStats(
                                    "127.0.0.1", port, sampleFile, mode, window, null);
                            printStats(stats, String.valueOf(lossPercent));
                            appendCsv(csvPath, stats, String.valueOf(lossPercent));
                        }
                    }
                }
            }
            System.out.println("Hoan tat benchmark. File CSV: " + csvPath.toAbsolutePath());
        } finally {
            deleteTree(tempRoot);
        }
    }

    private static UdpTransferService.UdpMode parseMode(String token) {
        switch (token.toLowerCase(Locale.ROOT)) {
            case "sw":
            case "stop-and-wait":
                return UdpTransferService.UdpMode.STOP_AND_WAIT;
            case "gbn":
            case "go-back-n":
                return UdpTransferService.UdpMode.GO_BACK_N;
            case "sr":
            case "selective-repeat":
                return UdpTransferService.UdpMode.SELECTIVE_REPEAT;
            default:
                throw new IllegalArgumentException("Che do khong hop le: " + token + " (dung sw, gbn, hoac sr).");
        }
    }

    private static void printStats(UdpTransferService.UdpTransferStats stats, String lossLabel) {
        TcpClientService.TransferResult r = stats.getResult();
        System.out.printf(Locale.US,
                "%-20s win=%-2d loss=%-3s%%  %.3fs  %.2f MiB/s  chunks=%d  sent=%d  retx=%d  timeouts=%d  dupAck=%d  sha=%s  %s%n",
                stats.getMode().getDisplayName(), stats.getWindowSize(), lossLabel,
                r.getElapsedSeconds(), r.getThroughputMBps(), stats.getTotalChunks(),
                stats.getPacketsSent(), stats.getRetransmissions(), stats.getTimeouts(),
                stats.getDuplicateAcks(), r.isHashesMatch() ? "OK" : "MISMATCH",
                r.isSuccess() ? "PASS" : "FAIL");
    }

    private static void appendCsv(Path csvPath, UdpTransferService.UdpTransferStats stats,
                                  String lossLabel) throws IOException {
        Path normalized = csvPath.toAbsolutePath().normalize();
        if (normalized.getParent() != null) {
            Files.createDirectories(normalized.getParent());
        }
        boolean writeHeader = !Files.exists(normalized) || Files.size(normalized) == 0;
        TcpClientService.TransferResult r = stats.getResult();
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(
                normalized, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND))) {
            if (writeHeader) {
                out.println(CSV_HEADER);
            }
            out.printf(Locale.US,
                    "%s,%s,%d,%d,%s,%.4f,%.4f,%d,%d,%d,%d,%d,%s,%s%n",
                    LocalDateTime.now().format(TS_FORMAT),
                    stats.getMode().name(),
                    stats.getWindowSize(),
                    r.getFileSize(),
                    lossLabel,
                    r.getElapsedSeconds(),
                    r.getThroughputMBps(),
                    stats.getTotalChunks(),
                    stats.getPacketsSent(),
                    stats.getRetransmissions(),
                    stats.getTimeouts(),
                    stats.getDuplicateAcks(),
                    r.isHashesMatch(),
                    r.isSuccess() ? "PASS" : "FAIL");
        }
    }

    private static void createDeterministicFile(Path path, long size) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int state = 0x51a7f00d;
        for (int i = 0; i < buffer.length; i++) {
            state = state * 1664525 + 1013904223;
            buffer[i] = (byte) (state >>> 24);
        }
        try (OutputStream out = Files.newOutputStream(path)) {
            long remaining = size;
            while (remaining > 0) {
                int count = (int) Math.min(buffer.length, remaining);
                out.write(buffer, 0, count);
                remaining -= count;
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            Path[] ordered = paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new);
            for (Path path : ordered) Files.deleteIfExists(path);
        }
    }

    private static void printUsage() {
        System.out.println("Su dung:");
        System.out.println("  java -cp .build/classes bt03tcpnhom02.SlidingWindowCli recv <dir> <port> <lossPercent>");
        System.out.println("  java -cp .build/classes bt03tcpnhom02.SlidingWindowCli send <sw|gbn|sr> <window> <file> <host> <port> [lossLabel] [csvPath]");
        System.out.println("  java -cp .build/classes bt03tcpnhom02.SlidingWindowCli bench <fileSizeBytes> <lossPercent> <windowsCsv> <repeats> <csvPath>");
    }
}
