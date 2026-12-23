package bt03tcpnhom02;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class TcpServerService {
    private final AtomicInteger clientCounter = new AtomicInteger();
    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private ExecutorService clientPool;
    private Consumer<String> logger = message -> { };

    public synchronized void start(int port, Path outputDirectory,
                                   Consumer<String> logConsumer) throws IOException {
        if (running) {
            throw new IOException("Server dang chay.");
        }
        if (port < 1 || port > 65535) {
            throw new IOException("Port phai tu 1 den 65535.");
        }

        Path normalizedDirectory = outputDirectory.toAbsolutePath().normalize();
        Files.createDirectories(normalizedDirectory);

        ServerSocket newServerSocket = new ServerSocket(port);
        newServerSocket.setReuseAddress(true);
        serverSocket = newServerSocket;
        logger = logConsumer == null ? message -> { } : logConsumer;
        clientPool = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "bt03-tcp-client-worker");
            thread.setDaemon(true);
            return thread;
        });
        running = true;

        log("Server dang lang nghe tai cong TCP " + port + ".");
        log("Ma dinh danh goi tin: " + TcpProtocol.GROUP_ID);
        log("Thu muc luu file: " + normalizedDirectory);

        Thread acceptThread = new Thread(
                () -> acceptLoop(newServerSocket, normalizedDirectory),
                "bt03-tcp-accept-thread");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        ServerSocket current = serverSocket;
        serverSocket = null;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ex) {
                log("Loi khi dong server: " + ex.getMessage());
            }
        }
        if (clientPool != null) {
            clientPool.shutdownNow();
            clientPool = null;
        }
        log("Server da dung.");
    }

    public boolean isRunning() {
        return running;
    }

    private void acceptLoop(ServerSocket listeningSocket, Path outputDirectory) {
        while (running && !listeningSocket.isClosed()) {
            try {
                Socket socket = listeningSocket.accept();
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(120_000);
                int clientNumber = clientCounter.incrementAndGet();
                log("Co ket noi moi #" + clientNumber + " tu " + socket.getRemoteSocketAddress());
                ExecutorService pool = clientPool;
                if (pool != null) {
                    pool.execute(() -> handleClient(socket, outputDirectory));
                } else {
                    socket.close();
                }
            } catch (IOException ex) {
                if (running) {
                    log("Loi chap nhan ket noi: " + ex.getMessage());
                }
                break;
            }
        }
    }

    private void handleClient(Socket socket, Path outputDirectory) {
        String remote = String.valueOf(socket.getRemoteSocketAddress());
        Path temporaryFile = null;
        DataOutputStream out = null;
        boolean validGroupId = false;

        try (Socket client = socket) {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(client.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(client.getOutputStream()));

            // Header: G021 | type | filenameLength | filename | fileSize | SHA-256 | file bytes.
            TcpProtocol.readAndCheckMagic(in);
            validGroupId = true;
            int messageType = in.readUnsignedByte();
            if (messageType != TcpProtocol.MESSAGE_UPLOAD) {
                throw new IOException("Loai thong diep khong duoc ho tro: " + messageType);
            }

            int filenameLength = in.readInt();
            if (filenameLength < 1 || filenameLength > TcpProtocol.MAX_FILENAME_BYTES) {
                throw new IOException("Do dai ten file khong hop le.");
            }
            byte[] filenameBytes = new byte[filenameLength];
            in.readFully(filenameBytes);
            String filename = new String(filenameBytes, StandardCharsets.UTF_8);
            validateFilename(filename);

            long fileSize = in.readLong();
            if (fileSize < 0 || fileSize > TcpProtocol.MAX_FILE_SIZE) {
                throw new IOException("Kich thuoc file khong hop le hoac vuot 10 GiB.");
            }

            byte[] expectedDigest = new byte[TcpProtocol.SHA256_LENGTH];
            in.readFully(expectedDigest);

            log("Bat dau nhan file: " + filename + " | " + fileSize + " byte | " + remote);
            temporaryFile = Files.createTempFile(outputDirectory, "bt03_upload_", ".part");
            MessageDigest digest = TcpProtocol.newSha256();
            long received = 0;
            long nextLogPercent = 10;
            byte[] buffer = new byte[TcpProtocol.BUFFER_SIZE];

            try (OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(temporaryFile))) {
                while (received < fileSize) {
                    int wanted = (int) Math.min(buffer.length, fileSize - received);
                    int count = in.read(buffer, 0, wanted);
                    if (count == -1) {
                        throw new IOException("Client dong ket noi som. Da nhan " + received
                                + "/" + fileSize + " byte.");
                    }
                    fileOut.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    received += count;

                    if (fileSize > 0) {
                        long percent = received * 100 / fileSize;
                        if (percent >= nextLogPercent) {
                            log("Dang nhan " + filename + ": " + percent + "%");
                            nextLogPercent = ((percent / 10) + 1) * 10;
                        }
                    }
                }
            }

            byte[] actualDigest = digest.digest();
            boolean checksumMatches = MessageDigest.isEqual(expectedDigest, actualDigest);
            if (!checksumMatches) {
                Files.deleteIfExists(temporaryFile);
                temporaryFile = null;
                String message = "THAT BAI: SHA-256 khong khop. File tam da bi xoa.";
                TcpProtocol.writeResponse(out, false, message, actualDigest);
                log(message + " Ten file: " + filename);
                return;
            }

            Path savedFile = moveToUniqueName(temporaryFile, outputDirectory, filename);
            temporaryFile = null;
            String message = "THANH CONG: Da nhan va kiem tra SHA-256. File luu tai: " + savedFile;
            TcpProtocol.writeResponse(out, true, message, actualDigest);
            log(message);
            log("SHA-256 server: " + TcpProtocol.toHex(actualDigest));

        } catch (Exception ex) {
            log("Nhan file that bai tu " + remote + ": " + ex.getMessage());
            // Neu da tao duoc luong phan hoi thi co gang bao loi cho Client.
            if (validGroupId && out != null && !socket.isClosed()) {
                try {
                    TcpProtocol.writeResponse(out, false,
                            "THAT BAI: " + safeMessage(ex), null);
                } catch (IOException ignored) {
                    // Ket noi co the da bi dong; log loi goc o tren.
                }
            }
        } finally {
            if (temporaryFile != null) {
                try {
                    Files.deleteIfExists(temporaryFile);
                } catch (IOException ex) {
                    log("Khong xoa duoc file tam " + temporaryFile + ": " + ex.getMessage());
                }
            }
        }
    }

    private static String safeMessage(Exception ex) {
        String message = ex.getMessage();
        return message == null || message.trim().isEmpty() ? ex.getClass().getSimpleName() : message;
    }

    private static void validateFilename(String filename) throws IOException {
        if (filename == null || filename.trim().isEmpty()
                || ".".equals(filename) || "..".equals(filename)
                || filename.contains("/") || filename.contains("\\")
                || filename.indexOf('\0') >= 0) {
            throw new IOException("Ten file khong hop le.");
        }
    }

    private static Path moveToUniqueName(Path temporaryFile, Path directory,
                                         String originalName) throws IOException {
        String base = originalName;
        String extension = "";
        int dot = originalName.lastIndexOf('.');
        if (dot > 0) {
            base = originalName.substring(0, dot);
            extension = originalName.substring(dot);
        }

        for (int index = 0; index < 10000; index++) {
            String candidateName = index == 0
                    ? originalName : base + "_" + index + extension;
            Path candidate = directory.resolve(candidateName);
            try {
                return Files.move(temporaryFile, candidate);
            } catch (FileAlreadyExistsException ex) {
                // Khong ghi de file cu; thu ten tiep theo.
            }
        }
        throw new IOException("Khong tim duoc ten file dich chua ton tai.");
    }

    private void log(String message) {
        logger.accept("[" + java.time.LocalTime.now().withNano(0) + "] " + message);
    }
}
