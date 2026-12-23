package bt03tcpnhom02;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

public class TcpClientService {

    public interface ProgressListener {
        void onStatus(String status);
        void onProgress(long sentBytes, long totalBytes);
    }

    public TransferResult sendFile(String serverHost, int port, Path file,
                                   ProgressListener listener) throws IOException {
        if (serverHost == null || serverHost.trim().isEmpty()) {
            throw new IOException("Vui long nhap IP hoac ten mien cua Server.");
        }
        if (port < 1 || port > 65535) {
            throw new IOException("Port phai tu 1 den 65535.");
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
        long startTime = System.nanoTime();

        notifyStatus(listener, "Dang ket noi den " + serverHost + ":" + port + "...");
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(serverHost.trim(), port), 10000);
            socket.setSoTimeout(120000);
            socket.setTcpNoDelay(true);

            DataOutputStream out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));

            TcpProtocol.writeMagic(out);
            out.writeByte(TcpProtocol.MESSAGE_UPLOAD);
            out.writeInt(filenameBytes.length);
            out.write(filenameBytes);
            out.writeLong(fileSize);
            out.write(localDigest);
            out.flush();

            notifyStatus(listener, "Dang truyen noi dung file...");
            long sent = 0;
            byte[] buffer = new byte[TcpProtocol.BUFFER_SIZE];
            try (InputStream fileInput = new BufferedInputStream(Files.newInputStream(normalizedFile))) {
                int count;
                while ((count = fileInput.read(buffer)) != -1) {
                    out.write(buffer, 0, count);
                    sent += count;
                    notifyProgress(listener, sent, fileSize);
                }
            }
            out.flush();

            notifyStatus(listener, "Da gui du lieu. Dang doi Server kiem tra SHA-256...");
            TcpProtocol.ServerReply reply = TcpProtocol.readResponse(in);
            long elapsedNanos = System.nanoTime() - startTime;
            double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
            double throughput = elapsedSeconds > 0
                    ? (fileSize / (1024.0 * 1024.0)) / elapsedSeconds : 0.0;

            byte[] serverDigest = reply.getSha256();
            boolean serverHashMatches = MessageDigest.isEqual(localDigest, serverDigest);
            boolean finalSuccess = reply.isSuccess() && serverHashMatches;
            String finalMessage = reply.getMessage();

            if (reply.isSuccess() && !serverHashMatches) {
                finalSuccess = false;
                finalMessage = "SHA-256 Server tra ve khong trung voi SHA-256 Client. Khong xac nhan file hop le.";
            }

            notifyStatus(listener, finalSuccess ? "Truyen file thanh cong." : "Server bao truyen file that bai.");
            return new TransferResult(finalSuccess, finalMessage, filename, fileSize,
                    elapsedSeconds, throughput, TcpProtocol.toHex(localDigest),
                    TcpProtocol.toHex(serverDigest), serverHashMatches);
        }
    }

    private static byte[] calculateSha256(Path file) throws IOException {
        MessageDigest digest = TcpProtocol.newSha256();
        byte[] buffer = new byte[TcpProtocol.BUFFER_SIZE];
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return digest.digest();
    }

    private static void notifyStatus(ProgressListener listener, String status) {
        if (listener != null) {
            listener.onStatus(status);
        }
    }

    private static void notifyProgress(ProgressListener listener, long sent, long total) {
        if (listener != null) {
            listener.onProgress(sent, total);
        }
    }

    public static final class TransferResult {
        private final boolean success;
        private final String message;
        private final String filename;
        private final long fileSize;
        private final double elapsedSeconds;
        private final double throughputMBps;
        private final String clientSha256;
        private final String serverSha256;
        private final boolean hashesMatch;

        public TransferResult(boolean success, String message, String filename, long fileSize,
                              double elapsedSeconds, double throughputMBps,
                              String clientSha256, String serverSha256, boolean hashesMatch) {
            this.success = success;
            this.message = message;
            this.filename = filename;
            this.fileSize = fileSize;
            this.elapsedSeconds = elapsedSeconds;
            this.throughputMBps = throughputMBps;
            this.clientSha256 = clientSha256;
            this.serverSha256 = serverSha256;
            this.hashesMatch = hashesMatch;
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public String getFilename() { return filename; }
        public long getFileSize() { return fileSize; }
        public double getElapsedSeconds() { return elapsedSeconds; }
        public double getThroughputMBps() { return throughputMBps; }
        public String getClientSha256() { return clientSha256; }
        public String getServerSha256() { return serverSha256; }
        public boolean isHashesMatch() { return hashesMatch; }
    }
}
