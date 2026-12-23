import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.Random;
import static java.nio.charset.StandardCharsets.*;

public class UdpStopAndWait {
    static final String GROUP_ID = "G021";   // mã định danh nhóm (4 byte đầu mỗi gói)
    static final int UDP_PORT = 6021;
    static final int CHUNK = 1000;           // dữ liệu tối đa mỗi gói (byte)
    static final int TIMEOUT_MS = 500;       // thời gian chờ ACK
    static final int MAX_RETRIES = 50;       // số lần gửi lại tối đa cho một gói
    static final int LINGER_MS = 2000;       // bên nhận chờ thêm để ACK lại khi ACK cuối bị mất
    static final byte T_META = 0, T_DATA = 1, T_LAST = 2, T_ACK = 3;
    static final int HDR = 4 + 1 + 4 + 2;    // id(4) + loại(1) + seq(4) + độ dài payload(2)
    static final Path CSV = Paths.get("results_udp_saw.csv");

    // ================= Gói tin =================
    static class Pkt {
        byte type;
        int seq;
        byte[] payload;
    }

    static byte[] encode(byte type, int seq, byte[] payload) {
        ByteBuffer b = ByteBuffer.allocate(HDR + payload.length);
        b.put(GROUP_ID.getBytes(US_ASCII)).put(type).putInt(seq)
         .putShort((short) payload.length).put(payload);
        return b.array();
    }

    // Trả về null nếu sai mã định danh hoặc gói bị hỏng
    static Pkt decode(byte[] data, int len) {
        if (len < HDR) return null;
        ByteBuffer b = ByteBuffer.wrap(data, 0, len);
        byte[] id = new byte[4];
        b.get(id);
        if (!new String(id, US_ASCII).equals(GROUP_ID)) return null;
        Pkt p = new Pkt();
        p.type = b.get();
        p.seq = b.getInt();
        int n = b.getShort() & 0xFFFF;
        if (n != len - HDR) return null;
        p.payload = new byte[n];
        b.get(p.payload);
        return p;
    }

    // Payload gói META (seq 0): độ dài tên (2) | kích thước (8) | SHA-256 (32) | tên (UTF-8)
    static byte[] metaPayload(String name, long size, byte[] sha) {
        byte[] n = name.getBytes(UTF_8);
        ByteBuffer b = ByteBuffer.allocate(2 + 8 + 32 + n.length);
        b.putShort((short) n.length).putLong(size).put(sha).put(n);
        return b.array();
    }

    // Chia file thành gói: seq 0 là META, seq 1..dataPkts là dữ liệu
    static byte[] buildPacket(RandomAccessFile raf, int seq, int dataPkts,
                              String name, long size, byte[] sha) throws IOException {
        if (seq == 0) {
            byte type = dataPkts == 0 ? T_LAST : T_META;
            return encode(type, 0, metaPayload(name, size, sha));
        }
        byte type = seq == dataPkts ? T_LAST : T_DATA;
        long off = (seq - 1) * (long) CHUNK;
        int len = (int) Math.min(CHUNK, size - off);
        byte[] data = new byte[len];
        raf.seek(off);
        raf.readFully(data);
        return encode(type, seq, data);
    }

    // ================= Bên gửi =================
    public static void send(Path file, String host, int port) throws Exception {
        long size = Files.size(file);
        byte[] sha = sha256(file);
        String name = file.getFileName().toString();
        int dataPkts = (int) ((size + CHUNK - 1) / CHUNK);
        int total = dataPkts + 1;
        InetAddress addr = InetAddress.getByName(host);

        long t0 = System.nanoTime();
        int retrans = 0;

        try (DatagramSocket sock = new DatagramSocket();
             RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            for (int seq = 0; seq < total; seq++) {
                byte[] pk = buildPacket(raf, seq, dataPkts, name, size, sha);
                int tries = 0;
                while (true) {
                    sock.send(new DatagramPacket(pk, pk.length, addr, port));
                    if (waitAck(sock, seq)) break;          // nhận đúng ACK: sang gói tiếp
                    tries++;
                    retrans++;
                    if (tries > MAX_RETRIES)
                        throw new IOException("Gói " + seq + " không có ACK sau " + MAX_RETRIES + " lần");
                    log("[SEND] Hết thời gian chờ gói " + seq + ", gửi lại lần " + tries);
                }
            }
        }

        double sec = (System.nanoTime() - t0) / 1e9;
        double mbps = size / (1024.0 * 1024) / sec;
        log(String.format("[SEND] Hoàn tất: %.2f s, %.3f MB/s, gửi lại %d lần", sec, mbps, retrans));
        appendCsv(String.format("UDP-SAW,%d,%d,%.3f,%.3f,%d", size, 0, sec, mbps, retrans));
    }

    // Chờ ACK đúng seq trong TIMEOUT_MS; bỏ qua ACK cũ (trùng)
    static boolean waitAck(DatagramSocket sock, int seq) throws IOException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        byte[] buf = new byte[64];
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) return false;
            sock.setSoTimeout((int) remain);
            DatagramPacket rp = new DatagramPacket(buf, buf.length);
            try {
                sock.receive(rp);
            } catch (SocketTimeoutException e) {
                return false;
            }
            Pkt a = decode(buf, rp.getLength());
            if (a != null && a.type == T_ACK && a.seq == seq) return true;
        }
    }

    // ================= Bên nhận =================
    public static void receive(Path outDir, int port, double lossRate) throws Exception {
        Files.createDirectories(outDir);
        Random rnd = new Random();
        int expected = 0, dup = 0, dropped = 0, bad = 0;
        OutputStream out = null;
        Path part = null, finalPath = null;
        long size = -1;
        byte[] sha = null;
        boolean finished = false;
        byte[] buf = new byte[HDR + CHUNK + 16];

        try (DatagramSocket sock = new DatagramSocket(port)) {
            while (true) {
                sock.setSoTimeout(finished ? LINGER_MS : 0);
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(dp);
                } catch (SocketTimeoutException e) {
                    break;  // đã có gói cuối và không còn gói nào trong LINGER_MS
                }

                // Công tắc giả lập mất gói (chỉ dùng để kiểm thử, không dùng để so sánh TCP/UDP)
                if (rnd.nextDouble() < lossRate) {
                    dropped++;
                    continue;
                }

                Pkt p = decode(buf, dp.getLength());
                if (p == null) {
                    bad++;
                    log("[RECV] Loại gói sai mã định danh hoặc gói hỏng");
                    continue;
                }

                if (p.seq == expected) {
                    // Gói mới đúng thứ tự
                    if (p.type == T_META) {
                        ByteBuffer m = ByteBuffer.wrap(p.payload);
                        int nl = m.getShort() & 0xFFFF;
                        size = m.getLong();
                        sha = new byte[32];
                        m.get(sha);
                        byte[] nb = new byte[nl];
                        m.get(nb);
                        String name = Paths.get(new String(nb, UTF_8)).getFileName().toString();
                        finalPath = outDir.resolve(name);
                        part = outDir.resolve(name + ".part");
                        out = new BufferedOutputStream(Files.newOutputStream(part));
                        log("[RECV] Nhận metadata: " + name + ", " + size + " byte");
                    } else {
                        out.write(p.payload);
                    }
                    expected++;
                    if (p.type == T_LAST) finished = true;
                    sendAck(sock, p.seq, dp.getAddress(), dp.getPort());
                } else if (p.seq < expected) {
                    // Gói trùng do bên gửi gửi lại: loại bỏ dữ liệu, chỉ ACK lại
                    dup++;
                    log("[RECV] Loại bỏ gói trùng " + p.seq);
                    sendAck(sock, p.seq, dp.getAddress(), dp.getPort());
                }
                // p.seq > expected không xảy ra với stop-and-wait: bỏ qua
            }
        }

        if (out == null) {
            log("[RECV] Không nhận được metadata");
            return;
        }
        out.close();

        boolean okSize = Files.size(part) == size;
        boolean okSha = MessageDigest.isEqual(sha256(part), sha);
        if (okSize && okSha) {
            Files.move(part, finalPath, StandardCopyOption.REPLACE_EXISTING);
            log("[RECV] THÀNH CÔNG: " + finalPath + " (SHA-256 khớp)");
        } else {
            Files.deleteIfExists(part);
            log("[RECV] THẤT BẠI: size khớp=" + okSize + ", SHA-256 khớp=" + okSha);
        }
        log(String.format("[RECV] Thống kê: loại do giả lập=%d, trùng=%d, sai id=%d", dropped, dup, bad));
    }

    static void sendAck(DatagramSocket sock, int seq, InetAddress addr, int port) throws IOException {
        byte[] ack = encode(T_ACK, seq, new byte[0]);
        sock.send(new DatagramPacket(ack, ack.length, addr, port));
    }

    // ================= Tiện ích =================
    static byte[] sha256(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        }
        return md.digest();
    }

    static void log(String msg) {
        System.out.println(new java.util.Date() + " " + msg);
    }

    static void appendCsv(String row) throws IOException {
        boolean fresh = !Files.exists(CSV);
        try (PrintWriter pw = new PrintWriter(new FileWriter(CSV.toFile(), true))) {
            if (fresh) pw.println("protocol,bytes,loss_rate,seconds,MBps,retransmits");
            pw.println(row);
        }
    }

    // ================= Điểm vào =================
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("Cách dùng:");
            System.out.println("  java UdpStopAndWait recv [thư_mục] [port] [tỉ_lệ_mất_0_to_1]");
            System.out.println("  java UdpStopAndWait send <file> <host> [port]");
            return;
        }
        if (args[0].equals("recv")) {
            receive(Paths.get(args.length > 1 ? args[1] : "received"),
                    args.length > 2 ? Integer.parseInt(args[2]) : UDP_PORT,
                    args.length > 3 ? Double.parseDouble(args[3]) : 0.0);
        } else if (args[0].equals("send")) {
            send(Paths.get(args[1]), args[2],
                 args.length > 3 ? Integer.parseInt(args[3]) : UDP_PORT);
        } else {
            System.out.println("Lệnh không hợp lệ: " + args[0]);
        }
    }
}
