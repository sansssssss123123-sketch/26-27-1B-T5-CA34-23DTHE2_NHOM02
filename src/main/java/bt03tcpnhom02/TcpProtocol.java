package bt03tcpnhom02;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

public final class TcpProtocol {
    public static final String GROUP_ID = "G021";
    public static final int TCP_PORT = 6020;

    public static final int MESSAGE_UPLOAD = 1;
    public static final int STATUS_FAILURE = 0;
    public static final int STATUS_SUCCESS = 1;

    public static final int SHA256_LENGTH = 32;
    public static final int MAX_FILENAME_BYTES = 1024;
    public static final int MAX_RESPONSE_MESSAGE_BYTES = 4096;
    public static final long MAX_FILE_SIZE = 10L * 1024L * 1024L * 1024L; // 10 GiB
    public static final int BUFFER_SIZE = 64 * 1024;

    private static final byte[] MAGIC = GROUP_ID.getBytes(StandardCharsets.US_ASCII);

    private TcpProtocol() {
    }

    public static void writeMagic(DataOutputStream out) throws IOException {
        out.write(MAGIC);
    }

    public static void readAndCheckMagic(DataInputStream in) throws IOException {
        byte[] received = new byte[MAGIC.length];
        in.readFully(received);
        if (!Arrays.equals(MAGIC, received)) {
            throw new IOException("Sai ma dinh danh. Chuong trinh chi chap nhan " + GROUP_ID + ".");
        }
    }

    public static void writeResponse(DataOutputStream out, boolean success,
                                     String message, byte[] actualSha256) throws IOException {
        byte[] messageBytes = message.getBytes(StandardCharsets.UTF_8);
        if (messageBytes.length > MAX_RESPONSE_MESSAGE_BYTES) {
            messageBytes = Arrays.copyOf(messageBytes, MAX_RESPONSE_MESSAGE_BYTES);
        }

        byte[] digest = actualSha256;
        if (digest == null || digest.length != SHA256_LENGTH) {
            digest = new byte[SHA256_LENGTH];
        }

        writeMagic(out);
        out.writeByte(success ? STATUS_SUCCESS : STATUS_FAILURE);
        out.writeInt(messageBytes.length);
        out.write(messageBytes);
        out.write(digest);
        out.flush();
    }

    public static ServerReply readResponse(DataInputStream in) throws IOException {
        readAndCheckMagic(in);
        int status = in.readUnsignedByte();
        int messageLength = in.readInt();
        if (messageLength < 0 || messageLength > MAX_RESPONSE_MESSAGE_BYTES) {
            throw new IOException("Do dai thong bao tu server khong hop le.");
        }

        byte[] messageBytes = new byte[messageLength];
        in.readFully(messageBytes);
        byte[] serverDigest = new byte[SHA256_LENGTH];
        in.readFully(serverDigest);

        if (status != STATUS_SUCCESS && status != STATUS_FAILURE) {
            throw new IOException("Ma trang thai phan hoi khong hop le: " + status);
        }

        return new ServerReply(status == STATUS_SUCCESS,
                new String(messageBytes, StandardCharsets.UTF_8), serverDigest);
    }

    public static MessageDigest newSha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IOException("Java khong ho tro SHA-256.", ex);
        }
    }

    public static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(String.format("%02x", value & 0xff));
        }
        return result.toString();
    }

    public static final class ServerReply {
        private final boolean success;
        private final String message;
        private final byte[] sha256;

        public ServerReply(boolean success, String message, byte[] sha256) {
            this.success = success;
            this.message = message;
            this.sha256 = sha256.clone();
        }

        public boolean isSuccess() {
            return success;
        }

        public String getMessage() {
            return message;
        }

        public byte[] getSha256() {
            return sha256.clone();
        }
    }
}
