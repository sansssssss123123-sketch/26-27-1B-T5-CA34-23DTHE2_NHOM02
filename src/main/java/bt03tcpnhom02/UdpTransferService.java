package bt03tcpnhom02;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * UDP file transfer implementation supporting:
 * - Stop-and-Wait (window = 1, cumulative ACK)
 * - Go-Back-N (window = 2..64, cumulative ACK)
 * - Selective Repeat (window = 2..64, selective per-packet SACK + out-of-order buffer)
 *
 * One receiver instance accepts one active upload at a time and validates the 4-byte G021 magic.
 */
public final class UdpTransferService implements AutoCloseable {
    public static final int UDP_PORT = 6021;
    public static final int MAX_WINDOW = 64;

    public enum UdpMode {
        STOP_AND_WAIT("UDP Stop-and-Wait"),
        GO_BACK_N("UDP Go-Back-N"),
        SELECTIVE_REPEAT("UDP Selective Repeat");

        private final String displayName;

        UdpMode(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    public static final class UdpTransferStats {
        private final UdpMode mode;
        private final int windowSize;
        private final int totalChunks;
        private final long packetsSent;
        private final long retransmissions;
        private final long timeouts;
        private final long duplicateAcks;
        private final TcpClientService.TransferResult result;

        public UdpTransferStats(UdpMode mode, int windowSize, int totalChunks,
                                long packetsSent, long retransmissions, long timeouts,
                                long duplicateAcks, TcpClientService.TransferResult result) {
            this.mode = mode;
            this.windowSize = windowSize;
            this.totalChunks = totalChunks;
            this.packetsSent = packetsSent;
            this.retransmissions = retransmissions;
            this.timeouts = timeouts;
            this.duplicateAcks = duplicateAcks;
            this.result = result;
        }

        public UdpMode getMode() { return mode; }
        public int getWindowSize() { return windowSize; }
        public int getTotalChunks() { return totalChunks; }
        public long getPacketsSent() { return packetsSent; }
        public long getRetransmissions() { return retransmissions; }
        public long getTimeouts() { return timeouts; }
        public long getDuplicateAcks() { return duplicateAcks; }
        public TcpClientService.TransferResult getResult() { return result; }
    }

    private static final int VERSION = 1;
    private static final int TYPE_META = 1;
    private static final int TYPE_META_ACK = 2;
    private static final int TYPE_DATA = 3;
    private static final int TYPE_ACK = 4;
    private static final int TYPE_FIN = 5;
    private static final int TYPE_RESULT = 6;
    private static final int TYPE_META_SR = 7;
    private static final int TYPE_SACK = 8;
    private static final int CHUNK_BYTES = 1000;
    private static final int HEADER_BYTES = 14;
    private static final int MAX_PACKET_BYTES = 1200;
    private static final int MAX_RESULT_MESSAGE_BYTES = 512;
    // Short timeout keeps Stop-and-Wait usable on a 50 MiB loss-injection run.
    private static final int CONTROL_TIMEOUT_MS = 350;
    private static final int DATA_TIMEOUT_LOOPBACK_MS = 5;
    private static final int SR_TIMEOUT_LOOPBACK_MS = 10;
    private static final int DATA_TIMEOUT_REMOTE_MS = 250;
    private static final long RECEIVE_IDLE_TIMEOUT_NANOS = 120_000_000_000L;
    private static final int MAX_CONTROL_ATTEMPTS = 15;
    private static final int MAX_DATA_RETRIES = 24;

    private final Random lossRandom;
    private volatile DatagramSocket socket;
    private volatile Thread worker;
    private volatile Consumer<String> logger = ignored -> { };
    private volatile int lossPercent;

    public UdpTransferService() {
        this(new SecureRandom().nextLong());
    }

    /** Uses a repeatable random stream for deterministic packet-loss tests. */
    public UdpTransferService(long lossSeed) {
        this.lossRandom = new Random(lossSeed);
    }

    /**
     * Binds the receiver immediately and starts its daemon receive thread.
     * Pass port 0 to ask the operating system for an available test port.
     */
    public synchronized void start(int port, Path outputDirectory, int lossPercent,
                                   Consumer<String> logger) throws IOException {
        if (socket != null && !socket.isClosed()) {
            throw new IOException("UDP Server dang chay.");
        }
        if (port < 0 || port > 65535) {
            throw new IOException("UDP port phai nam trong khoang 0 den 65535.");
        }
        if (lossPercent < 0 || lossPercent > 100) {
            throw new IOException("Ti le mat goi phai nam trong khoang 0 den 100%.");
        }
        if (outputDirectory == null) {
            throw new IOException("Thu muc luu file khong hop le.");
        }

        Path directory = outputDirectory.toAbsolutePath().normalize();
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory) || !Files.isWritable(directory)) {
            throw new IOException("Thu muc luu file khong the ghi: " + directory);
        }

        DatagramSocket newSocket = new DatagramSocket(null);
        try {
            newSocket.setReuseAddress(false);
            newSocket.bind(new InetSocketAddress(port));
            newSocket.setSoTimeout(500);
        } catch (IOException ex) {
            newSocket.close();
            throw ex;
        }

        this.lossPercent = lossPercent;
        this.logger = logger == null ? ignored -> { } : logger;
        this.socket = newSocket;
        Thread newWorker = new Thread(() -> receiveLoop(newSocket, directory),
                "udp-file-receiver-" + newSocket.getLocalPort());
        newWorker.setDaemon(true);
        this.worker = newWorker;
        newWorker.start();
        log("UDP Server dang lang nghe tai cong " + newSocket.getLocalPort()
                + " (mat goi DATA " + lossPercent + "%).");
    }

    /** Returns the bound port, or -1 if the receiver is stopped. */
    public int getLocalPort() {
        DatagramSocket current = socket;
        return current == null || current.isClosed() ? -1 : current.getLocalPort();
    }

    @Override
    public synchronized void close() {
        DatagramSocket current = socket;
        Thread currentWorker = worker;
        socket = null;
        worker = null;
        if (current != null) {
            current.close();
        }
        if (currentWorker != null && currentWorker != Thread.currentThread()) {
            currentWorker.interrupt();
            try {
                currentWorker.join(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Sends a file using cumulative-ACK Go-Back-N. A window of one is
     * Stop-and-Wait; accepted window sizes are 1 through 64.
     */
    public static TcpClientService.TransferResult sendFile(
            String host, int port, Path file, int windowSize,
            TcpClientService.ProgressListener listener) throws IOException {
        UdpMode mode = windowSize == 1 ? UdpMode.STOP_AND_WAIT : UdpMode.GO_BACK_N;
        return sendFileWithStats(host, port, file, mode, windowSize, listener).getResult();
    }

    /**
     * Sends a file using the selected UDP reliability mode and returns the
     * transfer result. Stop-and-Wait forces a window size of 1.
     */
    public static TcpClientService.TransferResult sendFile(
            String host, int port, Path file, UdpMode mode, int windowSize,
            TcpClientService.ProgressListener listener) throws IOException {
        return sendFileWithStats(host, port, file, mode, windowSize, listener).getResult();
    }

    /**
     * Sends a file using Stop-and-Wait, Go-Back-N, or Selective Repeat and
     * returns detailed packet/retransmission statistics for benchmarking.
     */
    public static UdpTransferStats sendFileWithStats(
            String host, int port, Path file, UdpMode mode, int windowSize,
            TcpClientService.ProgressListener listener) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("Vui long nhap IP hoac ten mien cua Server.");
        }
        if (port < 1 || port > 65535) {
            throw new IOException("UDP port phai tu 1 den 65535.");
        }
        if (mode == null) {
            throw new IOException("Che do UDP khong hop le.");
        }
        int effectiveWindow = mode == UdpMode.STOP_AND_WAIT ? 1 : windowSize;
        if (mode == UdpMode.STOP_AND_WAIT && windowSize != 1) {
            throw new IOException("Stop-and-Wait yeu cau kich thuoc cua so bang 1.");
        }
        if (effectiveWindow < 1 || effectiveWindow > MAX_WINDOW) {
            throw new IOException("Kich thuoc cua so phai tu 1 den " + MAX_WINDOW + ".");
        }
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IOException("File khong ton tai hoac khong doc duoc.");
        }

        Path normalizedFile = file.toAbsolutePath().normalize();
        long fileSize = Files.size(normalizedFile);
        if (fileSize < 0 || fileSize > TcpProtocol.MAX_FILE_SIZE) {
            throw new IOException("Kich thuoc file vuot gioi han 10 GiB.");
        }
        String filename = normalizedFile.getFileName().toString();
        byte[] filenameBytes = filename.getBytes(StandardCharsets.UTF_8);
        if (filenameBytes.length < 1 || filenameBytes.length > TcpProtocol.MAX_FILENAME_BYTES) {
            throw new IOException("Ten file qua dai.");
        }

        notifyStatus(listener, "Dang tinh SHA-256 truoc khi gui...");
        byte[] localDigest = calculateSha256(normalizedFile);
        int totalChunks = (int) ((fileSize + CHUNK_BYTES - 1L) / CHUNK_BYTES);
        long sessionId = new SecureRandom().nextLong();
        InetSocketAddress remote = new InetSocketAddress(host.trim(), port);
        long startNanos = System.nanoTime();

        try (DatagramSocket sender = new DatagramSocket()) {
            if (remote.isUnresolved()) {
                throw new IOException("Khong tim thay dia chi UDP Server: " + host);
            }
            sender.connect(remote);
            sender.setSoTimeout(CONTROL_TIMEOUT_MS);
            int metaType = mode == UdpMode.SELECTIVE_REPEAT ? TYPE_META_SR : TYPE_META;
            byte[] meta = encodeMeta(metaType, sessionId, filenameBytes, fileSize, localDigest,
                    totalChunks, effectiveWindow);
            notifyStatus(listener, "Dang ket noi UDP den " + host + ":" + port + "...");
            MetaReply metaReply = sendMetaAndWait(sender, remote, sessionId, meta, listener);
            if (!metaReply.success) {
                byte[] noDigest = new byte[TcpProtocol.SHA256_LENGTH];
                TcpClientService.TransferResult failed = result(false, metaReply.message, filename,
                        fileSize, startNanos, localDigest, noDigest, false);
                return new UdpTransferStats(mode, effectiveWindow, totalChunks, 0, 0, 0, 0, failed);
            }

            DataCounters counters = new DataCounters();
            if (mode == UdpMode.SELECTIVE_REPEAT) {
                notifyStatus(listener, "Dang truyen file bang UDP Selective Repeat (window="
                        + effectiveWindow + ")...");
                int srTimeoutMs = remote.getAddress().isLoopbackAddress()
                        ? SR_TIMEOUT_LOOPBACK_MS : DATA_TIMEOUT_REMOTE_MS;
                sendDataSelectiveRepeat(sender, remote, sessionId, normalizedFile, fileSize,
                        totalChunks, effectiveWindow, srTimeoutMs, counters, listener);
            } else {
                notifyStatus(listener, mode == UdpMode.STOP_AND_WAIT
                        ? "Dang truyen file bang UDP Stop-and-Wait..."
                        : "Dang truyen file bang UDP Go-Back-N (window=" + effectiveWindow + ")...");
                sender.setSoTimeout(remote.getAddress().isLoopbackAddress()
                        ? DATA_TIMEOUT_LOOPBACK_MS : DATA_TIMEOUT_REMOTE_MS);
                sendData(sender, remote, sessionId, normalizedFile, fileSize, totalChunks,
                        effectiveWindow, counters, listener);
            }

            notifyStatus(listener, "Da duoc ACK du lieu. Dang doi Server kiem tra SHA-256...");
            sender.setSoTimeout(CONTROL_TIMEOUT_MS);
            byte[] fin = encodePacket(TYPE_FIN, sessionId, null);
            ResultReply reply = sendFinAndWait(sender, remote, sessionId, fin, listener);
            boolean hashesMatch = MessageDigest.isEqual(localDigest, reply.digest);
            boolean success = reply.success && hashesMatch;
            String message = reply.message;
            if (reply.success && !hashesMatch) {
                message = "SHA-256 Server tra ve khong trung voi SHA-256 Client.";
            }
            notifyStatus(listener, success ? "Truyen file UDP thanh cong." :
                    "Server bao truyen file UDP that bai.");
            TcpClientService.TransferResult transferResult = result(success, message, filename,
                    fileSize, startNanos, localDigest, reply.digest, hashesMatch);
            return new UdpTransferStats(mode, effectiveWindow, totalChunks,
                    counters.packetsSent, counters.retransmissions, counters.timeouts,
                    counters.duplicateAcks, transferResult);
        }
    }

    private void receiveLoop(DatagramSocket receiver, Path outputDirectory) {
        ReceiveState active = null;
        CachedResult cached = null;
        byte[] buffer = new byte[MAX_PACKET_BYTES];
        try {
            while (!receiver.isClosed()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    receiver.receive(packet);
                } catch (SocketTimeoutException ignored) {
                    if (active != null
                            && System.nanoTime() - active.lastActivityNanos > RECEIVE_IDLE_TIMEOUT_NANOS) {
                        log("Het thoi gian cho goi UDP; da xoa file tam dang nhan.");
                        discardState(active);
                        active = null;
                    }
                    continue;
                } catch (SocketException ex) {
                    if (!receiver.isClosed()) {
                        log("UDP Server gap loi socket: " + ex.getMessage());
                    }
                    break;
                } catch (IOException ex) {
                    if (!receiver.isClosed()) {
                        log("UDP Server gap loi nhan goi: " + ex.getMessage());
                    }
                    break;
                }

                InetSocketAddress peer = new InetSocketAddress(packet.getAddress(), packet.getPort());
                try {
                    Packet decoded = decodePacket(packet.getData(), packet.getOffset(), packet.getLength());
                    if (decoded.type == TYPE_META || decoded.type == TYPE_META_SR) {
                        UdpMode requestedMode = decoded.type == TYPE_META_SR
                                ? UdpMode.SELECTIVE_REPEAT : UdpMode.GO_BACK_N;
                        if (cached != null && cached.sessionId == decoded.sessionId
                                && cached.peer.equals(peer)) {
                            continue; // Late duplicate after this transfer completed.
                        }
                        if (active != null && active.sessionId == decoded.sessionId
                                && active.peer.equals(peer)) {
                            sendPacket(receiver, peer, encodeMetaReply(decoded.sessionId,
                                    true, "Da nhan yeu cau truyen file."));
                        } else if (active != null) {
                            sendPacket(receiver, peer, encodeMetaReply(decoded.sessionId,
                                    false, "Server dang nhan mot file khac. Vui long thu lai."));
                        } else {
                            try {
                                MetaRequest request = decodeMeta(decoded.body);
                                UdpMode effectiveMode = requestedMode == UdpMode.SELECTIVE_REPEAT
                                        ? UdpMode.SELECTIVE_REPEAT
                                        : (request.windowSize == 1 ? UdpMode.STOP_AND_WAIT : UdpMode.GO_BACK_N);
                                active = openState(peer, decoded.sessionId, request, effectiveMode, outputDirectory);
                                sendPacket(receiver, peer, encodeMetaReply(decoded.sessionId,
                                        true, "Server san sang nhan file."));
                                log("Bat dau nhan " + request.filename + " ("
                                        + request.fileSize + " byte, " + effectiveMode.getDisplayName()
                                        + ", window=" + request.windowSize + ").");
                            } catch (IOException | IllegalArgumentException ex) {
                                sendPacket(receiver, peer, encodeMetaReply(decoded.sessionId,
                                        false, ex.getMessage() == null ? "Thong tin file khong hop le." : ex.getMessage()));
                            }
                        }
                    } else if (decoded.type == TYPE_DATA) {
                        if (active == null || active.sessionId != decoded.sessionId
                                || !active.peer.equals(peer)) {
                            continue;
                        }
                        active.receivedDataPackets++;
                        if (lossPercent > 0 && lossRandom.nextInt(100) < lossPercent) {
                            active.droppedDataPackets++;
                            continue;
                        }
                        active.lastActivityNanos = System.nanoTime();
                        if (active.mode == UdpMode.SELECTIVE_REPEAT) {
                            int ackSeq = acceptDataSelectiveRepeat(active, decoded.body);
                            if (ackSeq >= 0) {
                                sendPacket(receiver, peer, encodeSack(decoded.sessionId, ackSeq));
                            }
                        } else {
                            int next = acceptData(active, decoded.body);
                            sendPacket(receiver, peer, encodeAck(decoded.sessionId, next));
                        }
                    } else if (decoded.type == TYPE_FIN) {
                        if (active != null && active.sessionId == decoded.sessionId
                                && active.peer.equals(peer)) {
                            if (active.nextExpected == active.totalChunks) {
                                ReceiveState finished = active;
                                ReceiveCompletion completion = finishState(active);
                                active = null;
                                cached = new CachedResult(peer, decoded.sessionId, completion.wireBytes);
                                sendPacket(receiver, peer, completion.wireBytes);
                                String statsSummary = String.format(
                                        " [nhan=%d, bo_gia_lap=%d, trung=%d, ngoai_thu_tu=%d, buffer_max=%d]",
                                        finished.receivedDataPackets, finished.droppedDataPackets,
                                        finished.duplicateDataPackets, finished.outOfOrderDataPackets,
                                        finished.bufferedPeak);
                                log((completion.success
                                        ? "Da nhan va kiem tra SHA-256 thanh cong: " + completion.path
                                        : "SHA-256 khong trung khop; da xoa file tam.") + statsSummary);
                            }
                        } else if (cached != null && cached.sessionId == decoded.sessionId
                                && cached.peer.equals(peer)) {
                            sendPacket(receiver, peer, cached.wireBytes);
                        }
                    }
                } catch (IOException | RuntimeException ex) {
                    log("Bo qua goi UDP khong hop le: " + ex.getMessage());
                }
            }
        } finally {
            if (active != null) {
                discardState(active);
            }
            receiver.close();
            if (socket == receiver) {
                socket = null;
                worker = null;
            }
        }
    }

    private static ReceiveState openState(InetSocketAddress peer, long sessionId,
                                          MetaRequest request, UdpMode mode,
                                          Path outputDirectory) throws IOException {
        validateFilename(request.filename);
        if (request.fileSize < 0 || request.fileSize > TcpProtocol.MAX_FILE_SIZE) {
            throw new IOException("Kich thuoc file vuot gioi han 10 GiB.");
        }
        if (request.digest.length != TcpProtocol.SHA256_LENGTH
                || request.chunkBytes != CHUNK_BYTES
                || request.windowSize < 1 || request.windowSize > MAX_WINDOW) {
            throw new IOException("Thong so goi UDP khong hop le.");
        }
        long expectedChunks = (request.fileSize + CHUNK_BYTES - 1L) / CHUNK_BYTES;
        if (expectedChunks != request.totalChunks || expectedChunks > Integer.MAX_VALUE) {
            throw new IOException("Tong so goi UDP khong hop le.");
        }

        Path tempFile = Files.createTempFile(outputDirectory, ".g021-", ".part");
        try {
            return new ReceiveState(peer, sessionId, request, mode, tempFile,
                    Files.newOutputStream(tempFile), TcpProtocol.newSha256());
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(tempFile);
            throw ex;
        }
    }

    private static int acceptData(ReceiveState state, byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        if (body.length < 6) {
            throw new IOException("Goi DATA qua ngan.");
        }
        int sequence = in.readInt();
        int length = in.readUnsignedShort();
        if (length < 1 || length > CHUNK_BYTES || body.length != 6 + length) {
            throw new IOException("Do dai goi DATA khong hop le.");
        }
        if (sequence == state.nextExpected && sequence < state.totalChunks) {
            int expectedLength = (int) Math.min(CHUNK_BYTES,
                    state.fileSize - (long) sequence * CHUNK_BYTES);
            if (length != expectedLength) {
                throw new IOException("Do dai DATA khong khop voi kich thuoc file.");
            }
            byte[] data = new byte[length];
            in.readFully(data);
            state.output.write(data);
            state.digest.update(data);
            state.receivedBytes += length;
            state.nextExpected++;
        } else if (sequence < state.nextExpected) {
            state.duplicateDataPackets++;
        } else {
            state.outOfOrderDataPackets++;
        }
        // For an old duplicate or out-of-order packet this is a cumulative ACK.
        return state.nextExpected;
    }

    /**
     * Selective Repeat receive handler: buffers in-window out-of-order packets
     * up to windowSize, flushes contiguous chunks in order, and returns the
     * sequence number to acknowledge with SACK (or -1 if outside the window).
     */
    private static int acceptDataSelectiveRepeat(ReceiveState state, byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        if (body.length < 6) {
            throw new IOException("Goi DATA qua ngan.");
        }
        int sequence = in.readInt();
        int length = in.readUnsignedShort();
        if (length < 1 || length > CHUNK_BYTES || body.length != 6 + length) {
            throw new IOException("Do dai goi DATA khong hop le.");
        }
        if (sequence < 0 || sequence >= state.totalChunks) {
            return -1;
        }
        if (sequence < state.nextExpected) {
            state.duplicateDataPackets++;
            return sequence; // Re-ACK so sender can advance its base.
        }
        long windowEnd = (long) state.nextExpected + state.windowSize;
        if (sequence >= windowEnd) {
            state.outOfOrderDataPackets++;
            return -1; // Beyond receive window; drop without buffering.
        }
        int expectedLength = (int) Math.min(CHUNK_BYTES,
                state.fileSize - (long) sequence * CHUNK_BYTES);
        if (length != expectedLength) {
            throw new IOException("Do dai DATA khong khop voi kich thuoc file.");
        }
        byte[] data = new byte[length];
        in.readFully(data);
        if (sequence == state.nextExpected) {
            state.output.write(data);
            state.digest.update(data);
            state.receivedBytes += length;
            state.nextExpected++;
            // Flush any consecutive buffered chunks now unblocked.
            byte[] buffered;
            while ((buffered = state.srBuffer.remove(state.nextExpected)) != null) {
                state.output.write(buffered);
                state.digest.update(buffered);
                state.receivedBytes += buffered.length;
                state.nextExpected++;
            }
        } else if (state.srBuffer.containsKey(sequence)) {
            state.duplicateDataPackets++;
        } else {
            state.srBuffer.put(sequence, data);
            state.outOfOrderDataPackets++;
            if (state.srBuffer.size() > state.bufferedPeak) {
                state.bufferedPeak = state.srBuffer.size();
            }
        }
        return sequence;
    }

    private static ReceiveCompletion finishState(ReceiveState state) throws IOException {
        IOException closeFailure = null;
        try {
            state.output.close();
        } catch (IOException ex) {
            closeFailure = ex;
        }
        byte[] actualDigest = state.digest.digest();
        boolean success = closeFailure == null && state.receivedBytes == state.fileSize
                && MessageDigest.isEqual(state.expectedDigest, actualDigest);
        Path finalPath = null;
        String message;
        if (success) {
            try {
                finalPath = moveToUniqueFile(state.tempFile, state.outputDirectory,
                        state.filename, state.sessionId);
                message = "Truyen file thanh cong. SHA-256 khop.";
            } catch (IOException ex) {
                success = false;
                message = "Da kiem tra SHA-256 nhung khong luu duoc file: " + ex.getMessage();
                Files.deleteIfExists(state.tempFile);
            }
        } else {
            message = closeFailure != null ? "Loi khi ghi file nhan: " + closeFailure.getMessage()
                    : "SHA-256 khong khop hoac kich thuoc file sai.";
            Files.deleteIfExists(state.tempFile);
        }
        byte[] wire = encodeResult(state.sessionId, success, message, actualDigest);
        return new ReceiveCompletion(success, finalPath, wire);
    }

    private static Path moveToUniqueFile(Path temp, Path directory, String filename,
                                         long sessionId) throws IOException {
        String stem = filename;
        String extension = "";
        int dot = filename.lastIndexOf('.');
        if (dot > 0) {
            stem = filename.substring(0, dot);
            extension = filename.substring(dot);
        }
        for (int suffix = 0; suffix < 10000; suffix++) {
            String candidateName = suffix == 0 ? filename
                    : stem + " (" + suffix + ")" + extension;
            Path candidate = directory.resolve(candidateName).normalize();
            if (!candidate.getParent().equals(directory)) {
                throw new IOException("Ten file dich khong an toan.");
            }
            try {
                Files.createFile(candidate); // reserve this name without overwriting a prior upload
            } catch (java.nio.file.FileAlreadyExistsException ignored) {
                continue;
            }
            try {
                try {
                    Files.move(temp, candidate, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temp, candidate, StandardCopyOption.REPLACE_EXISTING);
                }
                return candidate;
            } catch (IOException ex) {
                Files.deleteIfExists(candidate);
                throw ex;
            }
        }
        throw new IOException("Khong tim duoc ten file dich duy nhat.");
    }

    private static void discardState(ReceiveState state) {
        try {
            state.output.close();
        } catch (IOException ignored) {
            // Best-effort cleanup during shutdown.
        }
        try {
            Files.deleteIfExists(state.tempFile);
        } catch (IOException ignored) {
            // Best-effort cleanup during shutdown.
        }
    }

    private static void sendData(DatagramSocket socket, InetSocketAddress remote,
                                 long sessionId, Path file, long fileSize, int totalChunks,
                                 int windowSize, DataCounters counters,
                                 TcpClientService.ProgressListener listener) throws IOException {
        int base = 0;
        int next = 0;
        int retryCount = 0;
        TreeMap<Integer, byte[]> outstanding = new TreeMap<>();
        try (InputStream input = Files.newInputStream(file)) {
            while (base < totalChunks) {
                while (next < totalChunks && next - base < windowSize) {
                    int length = (int) Math.min(CHUNK_BYTES,
                            fileSize - (long) next * CHUNK_BYTES);
                    byte[] data = new byte[length];
                    readFully(input, data);
                    byte[] datagram = encodeData(sessionId, next, data);
                    outstanding.put(next, datagram);
                    sendPacket(socket, remote, datagram);
                    counters.packetsSent++;
                    next++;
                }

                try {
                    DatagramPacket packet = receiveFrom(socket, remote);
                    Packet decoded = decodePacket(packet.getData(), packet.getOffset(), packet.getLength());
                    if (decoded.sessionId != sessionId || decoded.type != TYPE_ACK) {
                        continue;
                    }
                    int ack = decodeAck(decoded.body);
                    if (ack <= base || ack > next) {
                        counters.duplicateAcks++;
                        continue;
                    }
                    base = ack;
                    outstanding.headMap(base).clear();
                    retryCount = 0;
                    long ackedBytes = Math.min(fileSize, (long) base * CHUNK_BYTES);
                    notifyProgress(listener, ackedBytes, fileSize);
                } catch (SocketTimeoutException ex) {
                    retryCount++;
                    counters.timeouts++;
                    if (retryCount > MAX_DATA_RETRIES) {
                        throw new IOException("Qua nhieu lan cho ACK UDP. Kiem tra mang hoac Server.", ex);
                    }
                    for (byte[] datagram : outstanding.values()) {
                        sendPacket(socket, remote, datagram);
                        counters.packetsSent++;
                        counters.retransmissions++;
                    }
                }
            }
        }
        notifyProgress(listener, fileSize, fileSize);
    }

    /**
     * Selective Repeat sender: maintains per-packet timers inside the sliding
     * window [base, base + windowSize - 1] and retransmits only expired packets
     * instead of the entire unacknowledged window.
     */
    private static void sendDataSelectiveRepeat(DatagramSocket socket, InetSocketAddress remote,
                                                long sessionId, Path file, long fileSize,
                                                int totalChunks, int windowSize, int timeoutMs,
                                                DataCounters counters,
                                                TcpClientService.ProgressListener listener) throws IOException {
        int base = 0;
        int next = 0;
        long ackedBytes = 0;
        long timeoutNanos = timeoutMs * 1_000_000L;
        TreeMap<Integer, PendingPacket> outstanding = new TreeMap<>();
        try (InputStream input = Files.newInputStream(file)) {
            while (base < totalChunks) {
                while (next < totalChunks && next - base < windowSize) {
                    int length = (int) Math.min(CHUNK_BYTES,
                            fileSize - (long) next * CHUNK_BYTES);
                    byte[] data = new byte[length];
                    readFully(input, data);
                    byte[] datagram = encodeData(sessionId, next, data);
                    outstanding.put(next, new PendingPacket(datagram, length, System.nanoTime()));
                    sendPacket(socket, remote, datagram);
                    counters.packetsSent++;
                    next++;
                }

                long waitMs = remainingTimeoutMs(outstanding, timeoutNanos, timeoutMs);
                socket.setSoTimeout((int) waitMs);
                try {
                    DatagramPacket packet = receiveFrom(socket, remote);
                    Packet decoded = decodePacket(packet.getData(), packet.getOffset(), packet.getLength());
                    if (decoded.sessionId == sessionId && decoded.type == TYPE_SACK) {
                        int ackSeq = decodeAck(decoded.body);
                        PendingPacket removed = outstanding.remove(ackSeq);
                        if (removed != null) {
                            ackedBytes += removed.payloadLength;
                            while (base < next && !outstanding.containsKey(base)) {
                                base++;
                            }
                            notifyProgress(listener, Math.min(fileSize, ackedBytes), fileSize);
                        } else {
                            counters.duplicateAcks++;
                        }
                    }
                } catch (SocketTimeoutException ignored) {
                    // Check all expired packets below.
                }

                long now = System.nanoTime();
                boolean hadTimeout = false;
                for (PendingPacket pending : outstanding.values()) {
                    if (now - pending.sentAtNanos >= timeoutNanos) {
                        pending.retries++;
                        if (pending.retries > MAX_DATA_RETRIES) {
                            throw new IOException("Qua nhieu lan gui lai goi Selective Repeat. Kiem tra mang hoac Server.");
                        }
                        sendPacket(socket, remote, pending.datagram);
                        pending.sentAtNanos = now;
                        counters.packetsSent++;
                        counters.retransmissions++;
                        hadTimeout = true;
                    }
                }
                if (hadTimeout) {
                    counters.timeouts++;
                }
            }
        }
        notifyProgress(listener, fileSize, fileSize);
    }

    private static long remainingTimeoutMs(TreeMap<Integer, PendingPacket> outstanding,
                                           long timeoutNanos, int maxTimeoutMs) {
        long now = System.nanoTime();
        long earliestRemaining = timeoutNanos;
        for (PendingPacket pending : outstanding.values()) {
            long remaining = timeoutNanos - (now - pending.sentAtNanos);
            if (remaining < earliestRemaining) {
                earliestRemaining = remaining;
            }
        }
        long millis = (earliestRemaining + 999_999L) / 1_000_000L;
        if (millis < 1L) {
            return 1L;
        }
        return Math.min(millis, maxTimeoutMs);
    }

    private static MetaReply sendMetaAndWait(DatagramSocket socket, InetSocketAddress remote,
                                             long sessionId, byte[] packet,
                                             TcpClientService.ProgressListener listener) throws IOException {
        for (int attempt = 1; attempt <= MAX_CONTROL_ATTEMPTS; attempt++) {
            sendPacket(socket, remote, packet);
            try {
                DatagramPacket response = receiveFrom(socket, remote);
                Packet decoded = decodePacket(response.getData(), response.getOffset(), response.getLength());
                if (decoded.sessionId == sessionId && decoded.type == TYPE_META_ACK) {
                    return decodeMetaReply(decoded.body);
                }
            } catch (SocketTimeoutException ignored) {
                notifyStatus(listener, "Dang cho Server xac nhan UDP (" + attempt + "/"
                        + MAX_CONTROL_ATTEMPTS + ")...");
            }
        }
        throw new IOException("Khong nhan duoc phan hoi bat dau tu UDP Server.");
    }

    private static ResultReply sendFinAndWait(DatagramSocket socket, InetSocketAddress remote,
                                              long sessionId, byte[] packet,
                                              TcpClientService.ProgressListener listener) throws IOException {
        for (int attempt = 1; attempt <= MAX_CONTROL_ATTEMPTS; attempt++) {
            sendPacket(socket, remote, packet);
            try {
                long deadline = System.nanoTime() + CONTROL_TIMEOUT_MS * 1_000_000L;
                do {
                    DatagramPacket response = receiveFrom(socket, remote);
                    Packet decoded = decodePacket(response.getData(), response.getOffset(), response.getLength());
                    if (decoded.sessionId == sessionId && decoded.type == TYPE_RESULT) {
                        return decodeResult(decoded.body);
                    }
                } while (System.nanoTime() < deadline); // Ignore late ACKs from earlier windows.
            } catch (SocketTimeoutException ignored) {
                notifyStatus(listener, "Dang doi ket qua kiem tra file (" + attempt + "/"
                        + MAX_CONTROL_ATTEMPTS + ")...");
            }
        }
        throw new IOException("Khong nhan duoc ket qua kiem tra SHA-256 tu UDP Server.");
    }

    private static DatagramPacket receiveFrom(DatagramSocket socket,
                                              InetSocketAddress expectedPeer) throws IOException {
        byte[] buffer = new byte[MAX_PACKET_BYTES];
        while (true) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            if (packet.getAddress().equals(expectedPeer.getAddress())
                    && packet.getPort() == expectedPeer.getPort()) {
                return packet;
            }
        }
    }

    private static byte[] calculateSha256(Path file) throws IOException {
        MessageDigest digest = TcpProtocol.newSha256();
        byte[] buffer = new byte[TcpProtocol.BUFFER_SIZE];
        try (InputStream input = Files.newInputStream(file)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return digest.digest();
    }

    private static byte[] encodeMeta(int metaType, long sessionId, byte[] filename, long fileSize,
                                     byte[] digest, int totalChunks, int windowSize) throws IOException {
        return encodePacket(metaType, sessionId, out -> {
            out.writeShort(filename.length);
            out.write(filename);
            out.writeLong(fileSize);
            out.write(digest);
            out.writeShort(CHUNK_BYTES);
            out.writeInt(totalChunks);
            out.writeShort(windowSize);
        });
    }

    private static byte[] encodeData(long sessionId, int sequence, byte[] data) throws IOException {
        return encodePacket(TYPE_DATA, sessionId, out -> {
            out.writeInt(sequence);
            out.writeShort(data.length);
            out.write(data);
        });
    }

    private static byte[] encodeAck(long sessionId, int nextExpected) throws IOException {
        return encodePacket(TYPE_ACK, sessionId, out -> out.writeInt(nextExpected));
    }

    private static byte[] encodeSack(long sessionId, int sequence) throws IOException {
        return encodePacket(TYPE_SACK, sessionId, out -> out.writeInt(sequence));
    }

    private static byte[] encodeMetaReply(long sessionId, boolean success, String message) throws IOException {
        return encodePacket(TYPE_META_ACK, sessionId, out -> {
            out.writeByte(success ? 1 : 0);
            writeMessage(out, message);
        });
    }

    private static byte[] encodeResult(long sessionId, boolean success,
                                       String message, byte[] digest) throws IOException {
        return encodePacket(TYPE_RESULT, sessionId, out -> {
            out.writeByte(success ? 1 : 0);
            writeMessage(out, message);
            out.write(digest);
        });
    }

    private static byte[] encodePacket(int type, long sessionId, PacketWriter body) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.write(TcpProtocol.GROUP_ID.getBytes(StandardCharsets.US_ASCII));
        out.writeByte(VERSION);
        out.writeByte(type);
        out.writeLong(sessionId);
        if (body != null) {
            body.write(out);
        }
        out.flush();
        byte[] encoded = bytes.toByteArray();
        if (encoded.length > MAX_PACKET_BYTES) {
            throw new IOException("Goi UDP vuot gioi han kich thuoc.");
        }
        return encoded;
    }

    private static Packet decodePacket(byte[] bytes, int offset, int length) throws IOException {
        if (length < HEADER_BYTES || length > MAX_PACKET_BYTES) {
            throw new IOException("Kich thuoc goi UDP khong hop le.");
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes, offset, length));
        byte[] magic = new byte[4];
        in.readFully(magic);
        if (!Arrays.equals(magic, TcpProtocol.GROUP_ID.getBytes(StandardCharsets.US_ASCII))) {
            throw new IOException("Sai ma dinh danh UDP; can " + TcpProtocol.GROUP_ID + ".");
        }
        int version = in.readUnsignedByte();
        int type = in.readUnsignedByte();
        long sessionId = in.readLong();
        if (version != VERSION || type < TYPE_META || type > TYPE_SACK) {
            throw new IOException("Phien ban hoac loai goi UDP khong duoc ho tro.");
        }
        byte[] body = new byte[in.available()];
        in.readFully(body);
        return new Packet(type, sessionId, body);
    }

    private static MetaRequest decodeMeta(byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        if (body.length < 2) {
            throw new IOException("Goi META qua ngan.");
        }
        int nameLength = in.readUnsignedShort();
        if (nameLength < 1 || nameLength > TcpProtocol.MAX_FILENAME_BYTES
                || in.available() < nameLength + 8 + TcpProtocol.SHA256_LENGTH + 2 + 4 + 2) {
            throw new IOException("Ten file hoac do dai META khong hop le.");
        }
        byte[] name = new byte[nameLength];
        in.readFully(name);
        String filename = new String(name, StandardCharsets.UTF_8);
        long fileSize = in.readLong();
        byte[] digest = new byte[TcpProtocol.SHA256_LENGTH];
        in.readFully(digest);
        int chunkBytes = in.readUnsignedShort();
        int totalChunks = in.readInt();
        int window = in.readUnsignedShort();
        if (in.available() != 0) {
            throw new IOException("Goi META co du lieu thua.");
        }
        return new MetaRequest(filename, fileSize, digest, chunkBytes, totalChunks, window);
    }

    private static int decodeAck(byte[] body) throws IOException {
        if (body.length != 4) {
            throw new IOException("Goi ACK khong hop le.");
        }
        return new DataInputStream(new ByteArrayInputStream(body)).readInt();
    }

    private static MetaReply decodeMetaReply(byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        if (body.length < 3) {
            throw new IOException("Phan hoi META qua ngan.");
        }
        int status = in.readUnsignedByte();
        String message = readMessage(in);
        if (in.available() != 0 || status > 1) {
            throw new IOException("Phan hoi META khong hop le.");
        }
        return new MetaReply(status == 1, message);
    }

    private static ResultReply decodeResult(byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        if (body.length < 1 + 2 + TcpProtocol.SHA256_LENGTH) {
            throw new IOException("Phan hoi ket qua qua ngan.");
        }
        int status = in.readUnsignedByte();
        String message = readMessage(in);
        byte[] digest = new byte[TcpProtocol.SHA256_LENGTH];
        in.readFully(digest);
        if (in.available() != 0 || status > 1) {
            throw new IOException("Phan hoi ket qua khong hop le.");
        }
        return new ResultReply(status == 1, message, digest);
    }

    private static void writeMessage(DataOutputStream out, String message) throws IOException {
        byte[] bytes = (message == null ? "" : message).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_RESULT_MESSAGE_BYTES) {
            bytes = Arrays.copyOf(bytes, MAX_RESULT_MESSAGE_BYTES);
        }
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static String readMessage(DataInputStream in) throws IOException {
        int length = in.readUnsignedShort();
        if (length > MAX_RESULT_MESSAGE_BYTES || in.available() < length) {
            throw new IOException("Do dai thong bao UDP khong hop le.");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void validateFilename(String filename) throws IOException {
        if (filename == null || filename.isEmpty() || filename.equals(".") || filename.equals("..")
                || filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0
                || filename.indexOf(':') >= 0 || filename.indexOf(0) >= 0
                || !filename.equals(filename.trim())) {
            throw new IOException("Ten file nhan khong an toan.");
        }
    }

    private static void sendPacket(DatagramSocket socket, InetSocketAddress remote,
                                   byte[] bytes) throws IOException {
        socket.send(new DatagramPacket(bytes, bytes.length, remote));
    }

    private static void readFully(InputStream input, byte[] bytes) throws IOException {
        int offset = 0;
        while (offset < bytes.length) {
            int count = input.read(bytes, offset, bytes.length - offset);
            if (count < 0) {
                throw new IOException("File thay doi trong luc truyen.");
            }
            offset += count;
        }
    }

    private static TcpClientService.TransferResult result(boolean success, String message,
                                                          String filename, long fileSize,
                                                          long startNanos, byte[] localDigest,
                                                          byte[] serverDigest, boolean hashesMatch) {
        double elapsedSeconds = Math.max(0, System.nanoTime() - startNanos) / 1_000_000_000.0;
        double throughput = elapsedSeconds > 0
                ? (fileSize / (1024.0 * 1024.0)) / elapsedSeconds : 0.0;
        return new TcpClientService.TransferResult(success, message, filename, fileSize,
                elapsedSeconds, throughput, TcpProtocol.toHex(localDigest),
                TcpProtocol.toHex(serverDigest), hashesMatch);
    }

    private void log(String message) {
        try {
            logger.accept(message);
        } catch (RuntimeException ignored) {
            // A UI logger must not terminate the receiver thread.
        }
    }

    private static void notifyStatus(TcpClientService.ProgressListener listener, String status) {
        if (listener != null) {
            try {
                listener.onStatus(status);
            } catch (RuntimeException ignored) {
                // UI callbacks must not terminate the transport.
            }
        }
    }

    private static void notifyProgress(TcpClientService.ProgressListener listener,
                                       long sent, long total) {
        if (listener != null) {
            try {
                listener.onProgress(sent, total);
            } catch (RuntimeException ignored) {
                // UI callbacks must not terminate the transport.
            }
        }
    }

    private interface PacketWriter {
        void write(DataOutputStream out) throws IOException;
    }

    private static final class Packet {
        private final int type;
        private final long sessionId;
        private final byte[] body;

        private Packet(int type, long sessionId, byte[] body) {
            this.type = type;
            this.sessionId = sessionId;
            this.body = body;
        }
    }

    private static final class MetaRequest {
        private final String filename;
        private final long fileSize;
        private final byte[] digest;
        private final int chunkBytes;
        private final int totalChunks;
        private final int windowSize;

        private MetaRequest(String filename, long fileSize, byte[] digest,
                            int chunkBytes, int totalChunks, int windowSize) {
            this.filename = filename;
            this.fileSize = fileSize;
            this.digest = digest;
            this.chunkBytes = chunkBytes;
            this.totalChunks = totalChunks;
            this.windowSize = windowSize;
        }
    }

    private static final class MetaReply {
        private final boolean success;
        private final String message;

        private MetaReply(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    private static final class ResultReply {
        private final boolean success;
        private final String message;
        private final byte[] digest;

        private ResultReply(boolean success, String message, byte[] digest) {
            this.success = success;
            this.message = message;
            this.digest = digest;
        }
    }

    private static final class DataCounters {
        private long packetsSent;
        private long retransmissions;
        private long timeouts;
        private long duplicateAcks;
    }

    private static final class PendingPacket {
        private final byte[] datagram;
        private final int payloadLength;
        private long sentAtNanos;
        private int retries;

        private PendingPacket(byte[] datagram, int payloadLength, long sentAtNanos) {
            this.datagram = datagram;
            this.payloadLength = payloadLength;
            this.sentAtNanos = sentAtNanos;
        }
    }

    private static final class ReceiveState {
        private final InetSocketAddress peer;
        private final long sessionId;
        private final String filename;
        private final long fileSize;
        private final byte[] expectedDigest;
        private final int totalChunks;
        private final int windowSize;
        private final UdpMode mode;
        private final Path tempFile;
        private final Path outputDirectory;
        private final java.io.OutputStream output;
        private final MessageDigest digest;
        private final TreeMap<Integer, byte[]> srBuffer = new TreeMap<>();
        private int nextExpected;
        private long receivedBytes;
        private long receivedDataPackets;
        private long droppedDataPackets;
        private long duplicateDataPackets;
        private long outOfOrderDataPackets;
        private int bufferedPeak;
        private long lastActivityNanos = System.nanoTime();

        private ReceiveState(InetSocketAddress peer, long sessionId, MetaRequest request,
                             UdpMode mode, Path tempFile, java.io.OutputStream output,
                             MessageDigest digest) {
            this.peer = peer;
            this.sessionId = sessionId;
            this.filename = request.filename;
            this.fileSize = request.fileSize;
            this.expectedDigest = request.digest.clone();
            this.totalChunks = request.totalChunks;
            this.windowSize = request.windowSize;
            this.mode = mode;
            this.tempFile = tempFile;
            this.outputDirectory = tempFile.getParent();
            this.output = output;
            this.digest = digest;
        }
    }

    private static final class ReceiveCompletion {
        private final boolean success;
        private final Path path;
        private final byte[] wireBytes;

        private ReceiveCompletion(boolean success, Path path, byte[] wireBytes) {
            this.success = success;
            this.path = path;
            this.wireBytes = wireBytes;
        }
    }

    private static final class CachedResult {
        private final InetSocketAddress peer;
        private final long sessionId;
        private final byte[] wireBytes;

        private CachedResult(InetSocketAddress peer, long sessionId, byte[] wireBytes) {
            this.peer = peer;
            this.sessionId = sessionId;
            this.wireBytes = wireBytes;
        }
    }
}
