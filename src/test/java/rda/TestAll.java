package rda;

import rda.capture.FrameEncoder;
import rda.capture.FrameSource;
import rda.client.RemoteClient;
import rda.network.Codec;
import rda.network.Message;
import rda.network.MessageCodec;
import rda.server.InputSink;
import rda.server.RemoteServer;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Kiểm thử đơn vị và tích hợp, không cần CUNG cấp màn hình thật (chạy được headless). */
public final class TestAll {

    static int passed = 0;

    public static void main(String[] args) throws Exception {
        codecRoundTrip();
        oversizedPayloadRejected();
        gzipIsLossless();
        jpegIsCloseToOriginal();
        loopbackSession();
        System.out.println("\nTất cả " + passed + " kiểm thử đã pass.");
    }

    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("PASS: " + name);
    }

    static void codecRoundTrip() throws IOException {
        List<Message> msgs = List.of(
                new Message.Hello(1, Codec.JPEG, 70),
                new Message.Frame(4, 3, Codec.GZIP, new byte[]{1, 2, 3, 4, 5}),
                new Message.Mouse(Message.MouseAction.PRESS, 120, 480, 3),
                new Message.Key(Message.KeyAction.RELEASE, 65),
                new Message.Bye());
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        for (Message m : msgs) MessageCodec.write(out, m);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bos.toByteArray()));
        for (Message expected : msgs) {
            Message got = MessageCodec.read(in);
            check(sameMessage(expected, got), "khớp thông điệp " + expected.getClass().getSimpleName());
        }
    }

    static boolean sameMessage(Message a, Message b) {
        if (a instanceof Message.Frame fa && b instanceof Message.Frame fb) {
            return fa.width() == fb.width() && fa.height() == fb.height()
                    && fa.codec() == fb.codec() && java.util.Arrays.equals(fa.data(), fb.data());
        }
        return a.equals(b);
    }

    static void oversizedPayloadRejected() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.writeByte(2);                                  // kiểu FRAME
        d.writeInt(MessageCodec.MAX_PAYLOAD + 1);        // độ dài vượt giới hạn
        boolean threw = false;
        try {
            MessageCodec.read(new DataInputStream(new ByteArrayInputStream(bos.toByteArray())));
        } catch (IOException e) {
            threw = true;
        }
        check(threw, "từ chối thông điệp vượt giới hạn kích thước");
    }

    static BufferedImage pattern(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                img.setRGB(x, y, ((x * 3) & 0xFF) << 16 | ((y * 5) & 0xFF) << 8 | ((x ^ y) & 0xFF));
        return img;
    }

    static void gzipIsLossless() throws IOException {
        BufferedImage src = pattern(200, 120);
        try (FrameEncoder enc = new FrameEncoder(Codec.GZIP, 0)) {
            Message.Frame f = enc.encode(src);
            BufferedImage dec = FrameEncoder.decode(f);
            check(dec.getWidth() == 200 && dec.getHeight() == 120, "GZIP giữ đúng kích thước");
            boolean same = true;
            for (int y = 0; y < 120 && same; y++)
                for (int x = 0; x < 200 && same; x++)
                    same = src.getRGB(x, y) == dec.getRGB(x, y);
            check(same, "GZIP khôi phục đúng từng điểm ảnh");
            check(f.data().length < 200 * 120 * 3, "GZIP làm giảm kích thước dữ liệu");
        }
    }

    static void jpegIsCloseToOriginal() throws IOException {
        BufferedImage src = pattern(200, 120);
        try (FrameEncoder enc = new FrameEncoder(Codec.JPEG, 90)) {
            Message.Frame f = enc.encode(src);
            BufferedImage dec = FrameEncoder.decode(f);
            check(dec.getWidth() == 200 && dec.getHeight() == 120, "JPEG giữ đúng kích thước");
            long diff = 0;
            for (int y = 0; y < 120; y++)
                for (int x = 0; x < 200; x++) {
                    int a = src.getRGB(x, y), b = dec.getRGB(x, y);
                    diff += Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF));
                    diff += Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF));
                    diff += Math.abs((a & 0xFF) - (b & 0xFF));
                }
            double mean = diff / (200.0 * 120 * 3);
            check(mean < 10, "JPEG chất lượng 90 có sai số trung bình thấp (" + String.format("%.2f", mean) + ")");
        }
    }

    static void loopbackSession() throws Exception {
        FrameSource fake = new FrameSource() {
            int n = 0;
            @Override
            public BufferedImage capture() {
                BufferedImage img = new BufferedImage(160, 90, BufferedImage.TYPE_3BYTE_BGR);
                img.setRGB(0, 0, (n++ * 40) & 0xFFFFFF);
                return img;
            }
        };
        List<Message> received = new ArrayList<>();
        CountDownLatch events = new CountDownLatch(3);
        InputSink sink = new InputSink() {
            @Override public synchronized void mouse(Message.Mouse e) { received.add(e); events.countDown(); }
            @Override public synchronized void key(Message.Key e) { received.add(e); events.countDown(); }
        };

        try (ServerSocket ss = new ServerSocket(0)) {
            RemoteServer server = new RemoteServer(ss.getLocalPort(), fake, sink, 20, s -> {});
            Thread serverThread = new Thread(() -> {
                try { server.serveOne(ss); } catch (IOException e) { throw new RuntimeException(e); }
            });
            serverThread.start();

            CountDownLatch frames = new CountDownLatch(5);
            List<Integer> sizes = new ArrayList<>();
            RemoteClient client = new RemoteClient("127.0.0.1", ss.getLocalPort(), Codec.GZIP, 70,
                    new RemoteClient.Listener() {
                        @Override public void onFrame(BufferedImage image) {
                            synchronized (sizes) { sizes.add(image.getWidth() * 1000 + image.getHeight()); }
                            frames.countDown();
                        }
                        @Override public void onDisconnected(String reason) { }
                    });

            check(frames.await(5, TimeUnit.SECONDS), "nhận được ít nhất 5 khung hình qua socket");
            client.send(new Message.Mouse(Message.MouseAction.MOVE, 10, 20, 0));
            client.send(new Message.Mouse(Message.MouseAction.PRESS, 10, 20, 1));
            client.send(new Message.Key(Message.KeyAction.PRESS, 65));
            check(events.await(5, TimeUnit.SECONDS), "Server nhận đủ 3 sự kiện điều khiển");
            client.close();
            serverThread.join(5000);
            check(!serverThread.isAlive(), "phiên kết thúc sạch sau khi Client gửi BYE");

            synchronized (sizes) {
                check(sizes.stream().allMatch(v -> v == 160 * 1000 + 90), "khung hình giữ đúng kích thước 160×90");
            }
            synchronized (received) {
                check(received.get(0).equals(new Message.Mouse(Message.MouseAction.MOVE, 10, 20, 0)),
                        "sự kiện chuột MOVE đến đúng thứ tự và tọa độ");
                check(received.get(2).equals(new Message.Key(Message.KeyAction.PRESS, 65)),
                        "sự kiện phím đến đúng thứ tự và mã phím");
            }
        }
    }
}
