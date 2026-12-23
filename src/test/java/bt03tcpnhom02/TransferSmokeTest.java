package bt03tcpnhom02;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Dependency-free end-to-end transport smoke test. Run with:
 *   java -cp target/classes:target/test-classes bt03tcpnhom02.TransferSmokeTest
 * Add --repeat=3 for three no-loss trials of each transport (the required report run).
 */
public final class TransferSmokeTest {
    private static final long LARGE_FILE_SIZE = 50L * 1024 * 1024;
    private static final long TRANSFER_TIMEOUT_MILLIS = 90_000;

    private TransferSmokeTest() { }

    public static void main(String[] args) throws Exception {
        int repetitions = parseRepetitions(args);
        Path root = Files.createTempDirectory("bt03-transfer-smoke-");
        try {
            Path largeFile = root.resolve("payload-50mb.bin");
            createDeterministicFile(largeFile, LARGE_FILE_SIZE);
            Path emptyFile = root.resolve("empty.bin");
            Files.createFile(emptyFile);

            for (int trial = 1; trial <= repetitions; trial++) {
                System.out.printf("[trial %d/%d] 50 MiB, no packet loss%n", trial, repetitions);
                runTcp(largeFile, root.resolve("tcp-" + trial), "tcp-large");
                runUdp(largeFile, root.resolve("udp-sw-" + trial), 1, 0, "udp-stop-wait-large");
                runUdp(largeFile, root.resolve("udp-gbn-" + trial), 32, 0, "udp-gbn-large");
            }

            System.out.println("[extra] empty TCP file");
            runTcp(emptyFile, root.resolve("tcp-empty"), "tcp-empty");

            Path lossSample = root.resolve("payload-loss-test.bin");
            createDeterministicFile(lossSample, 128L * 1024);
            System.out.println("[extra] UDP with receiver-side 15% DATA loss");
            runUdp(lossSample, root.resolve("udp-sw-loss"), 1, 15, "udp-stop-wait-loss15");
            runUdp(lossSample, root.resolve("udp-gbn-loss"), 16, 15, "udp-gbn-loss15");
            System.out.println("PASS: all transfers succeeded and received bytes match source SHA-256.");
        } finally {
            deleteTree(root);
        }
    }

    private static int parseRepetitions(String[] args) {
        int repetitions = 1;
        for (String arg : args) {
            if (arg.startsWith("--repeat=")) {
                repetitions = Integer.parseInt(arg.substring("--repeat=".length()));
            } else {
                throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }
        if (repetitions < 1 || repetitions > 10) {
            throw new IllegalArgumentException("--repeat must be between 1 and 10.");
        }
        return repetitions;
    }

    private static void runTcp(Path source, Path destination, String label) throws Exception {
        Files.createDirectories(destination);
        int port = reserveTcpPort();
        TcpServerService server = new TcpServerService();
        server.start(port, destination, ignored -> { });
        try {
            TcpClientService.TransferResult result = withinTimeout(label,
                    () -> new TcpClientService().sendFile("127.0.0.1", port, source, listener(label)));
            verifyResult(source, result, destination, label);
        } finally {
            server.stop();
        }
    }

    private static void runUdp(Path source, Path destination, int window,
                               int lossPercent, String label) throws Exception {
        Files.createDirectories(destination);
        try (UdpTransferService server = new UdpTransferService()) {
            server.start(0, destination, lossPercent, ignored -> { });
            int port = server.getLocalPort();
            TcpClientService.TransferResult result = withinTimeout(label,
                    () -> UdpTransferService.sendFile("127.0.0.1", port,
                            source, window, listener(label)));
            verifyResult(source, result, destination, label);
        }
    }

    private static TcpClientService.ProgressListener listener(String label) {
        AtomicLong lastProgress = new AtomicLong(-1);
        AtomicLong totalBytes = new AtomicLong(-1);
        return new TcpClientService.ProgressListener() {
            @Override public void onStatus(String status) {
                if (status == null || status.trim().isEmpty()) {
                    throw new AssertionError(label + " emitted blank status");
                }
            }

            @Override public void onProgress(long bytes, long total) {
                if (bytes < 0 || total < 0 || bytes > total) {
                    throw new AssertionError(label + " emitted invalid progress " + bytes + "/" + total);
                }
                long priorTotal = totalBytes.get();
                if (priorTotal != -1 && priorTotal != total) {
                    throw new AssertionError(label + " changed total size during transfer");
                }
                totalBytes.compareAndSet(-1, total);
                long priorBytes = lastProgress.getAndSet(bytes);
                if (bytes < priorBytes) {
                    throw new AssertionError(label + " progress went backwards");
                }
            }
        };
    }

    private static void verifyResult(Path source, TcpClientService.TransferResult result,
                                     Path destination, String label) throws Exception {
        check(result != null, label + " returned no result");
        check(result.isSuccess(), label + " failed: " + result.getMessage());
        check(result.isHashesMatch(), label + " SHA-256 mismatch according to sender");
        String expectedHash = sha256(source);
        check(expectedHash.equalsIgnoreCase(result.getClientSha256()), label + " client digest differs from source");
        check(expectedHash.equalsIgnoreCase(result.getServerSha256()), label + " server digest differs from source");
        check(Files.size(source) == result.getFileSize(), label + " reported wrong file size");
        check(result.getElapsedSeconds() >= 0 && Double.isFinite(result.getThroughputMBps()),
                label + " returned invalid performance metrics");

        Path received;
        try (java.util.stream.Stream<Path> stream = Files.list(destination)) {
            received = stream.filter(Files::isRegularFile).findFirst()
                    .orElseThrow(() -> new AssertionError(label + " saved no output file"));
        }
        check(Files.size(source) == Files.size(received), label + " received file size differs");
        check(expectedHash.equals(sha256(received)), label + " received file bytes differ");
        System.out.printf("  PASS %-22s %.2f MiB, %.2f s, %.2f MiB/s%n", label,
                result.getFileSize() / (1024.0 * 1024.0),
                result.getElapsedSeconds(), result.getThroughputMBps());
    }

    private static <T> T withinTimeout(String label, IoSupplier<T> action) throws Exception {
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "smoke-" + label);
            thread.setDaemon(true);
            return thread;
        });
        try {
            return executor.submit(action::get).get(TRANSFER_TIMEOUT_MILLIS,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new RuntimeException(cause);
        } catch (java.util.concurrent.TimeoutException ex) {
            throw new AssertionError(label + " exceeded " + TRANSFER_TIMEOUT_MILLIS + " ms", ex);
        } finally {
            executor.shutdownNow();
        }
    }

    private static int reserveTcpPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static void createDeterministicFile(Path path, long size) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int state = 0x0a11ce55;
        for (int i = 0; i < buffer.length; i++) {
            state = state * 1664525 + 1013904223;
            buffer[i] = (byte) (state >>> 24);
        }
        try (java.io.OutputStream out = Files.newOutputStream(path)) {
            long remaining = size;
            while (remaining > 0) {
                int count = (int) Math.min(buffer.length, remaining);
                out.write(buffer, 0, count);
                remaining -= count;
            }
        }
    }

    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest.digest()) hex.append(String.format("%02x", b & 0xff));
        return hex.toString();
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            Path[] ordered = paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new);
            for (Path path : ordered) Files.deleteIfExists(path);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @FunctionalInterface private interface IoSupplier<T> { T get() throws Exception; }
}
