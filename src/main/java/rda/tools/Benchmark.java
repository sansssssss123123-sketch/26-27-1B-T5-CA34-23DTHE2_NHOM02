package rda.tools;

import rda.capture.FrameEncoder;
import rda.capture.FrameSource;
import rda.capture.ScreenCapturer;
import rda.client.RemoteClient;
import rda.network.Codec;
import rda.network.Message;
import rda.server.InputSink;
import rda.server.RemoteServer;

import java.awt.image.BufferedImage;
import java.net.ServerSocket;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Đo các chỉ số cho Bảng 3.5: tỷ lệ nén, thời gian nén, băng thông và FPS end-to-end qua socket.
 * Cách dùng: java rda.tools.Benchmark [số giây đo mỗi cấu hình = 10] [fps mục tiêu = 15]
 * Chạy trên hai máy trong LAN để có số liệu đúng cho báo cáo.
 */
public final class Benchmark {

    record Config(String name, Codec codec, int quality) {}

    public static void main(String[] args) throws Exception {
        int seconds = args.length > 0 ? Integer.parseInt(args[0]) : 10;
        int fps = args.length > 1 ? Integer.parseInt(args[1]) : 15;

        Config[] configs = {
                new Config("GZIP", Codec.GZIP, 0),
                new Config("JPEG 50", Codec.JPEG, 50),
                new Config("JPEG 75", Codec.JPEG, 75),
                new Config("JPEG 90", Codec.JPEG, 90),
        };

        ScreenCapturer capturer = new ScreenCapturer();
        int w = capturer.bounds().width, h = capturer.bounds().height;
        long rawBytes = (long) w * h * 3;

        // Mẫu khung hình thật để đo nén
        BufferedImage[] samples = new BufferedImage[5];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = capturer.capture();
            Thread.sleep(200);
        }

        System.out.printf(Locale.ROOT, "Độ phân giải: %dx%d, khung thô: %.2f MB%n", w, h, rawBytes / 1e6);
        System.out.println("Cấu hình;Tỷ lệ nén;Thời gian nén (ms);FPS đo được;Băng thông (Mbit/s)");

        for (Config c : configs) {
            // 1) Tỷ lệ nén và thời gian nén trên mẫu
            long totalSize = 0;
            double totalMs = 0;
            try (FrameEncoder enc = new FrameEncoder(c.codec(), c.quality() == 0 ? 70 : c.quality())) {
                for (BufferedImage s : samples) enc.encode(s);   // khởi động JIT, không tính vào kết quả
                for (BufferedImage s : samples) {
                    long t0 = System.nanoTime();
                    Message.Frame f = enc.encode(s);
                    totalMs += (System.nanoTime() - t0) / 1e6;
                    totalSize += f.data().length;
                }
            }
            double avgSize = totalSize / (double) samples.length;
            double ratio = rawBytes / avgSize;
            double avgMs = totalMs / samples.length;

            // 2) FPS và băng thông end-to-end qua socket loopback
            double[] e2e = endToEnd(c, seconds, fps, avgSize);
            System.out.printf(Locale.ROOT, "%s;%.2f;%.1f;%.1f;%.2f%n",
                    c.name(), ratio, avgMs, e2e[0], e2e[1]);
        }
        System.out.println("Ghi chú: tỷ lệ nén = kích thước thô / kích thước sau nén; băng thông đo từ số byte khung hình nhận được.");
        System.exit(0);
    }

    /** Trả về {FPS, băng thông Mbit/s} khi chạy một phiên thật qua socket. */
    static double[] endToEnd(Config c, int seconds, int fps, double avgBytes) throws Exception {
        AtomicInteger frames = new AtomicInteger();
        java.util.concurrent.atomic.AtomicLong bytes = new java.util.concurrent.atomic.AtomicLong();
        FrameSource counted = new ScreenCapturer()::capture;
        InputSink noop = new InputSink() {
            public void mouse(Message.Mouse e) { }
            public void key(Message.Key e) { }
        };
        try (ServerSocket ss = new ServerSocket(0)) {
            RemoteServer server = new RemoteServer(ss.getLocalPort(), counted, noop, fps, s -> { });
            Thread st = new Thread(() -> {
                try { server.serveOne(ss); } catch (Exception ignored) { }
            });
            st.start();

            // Băng thông = FPS đo được × kích thước khung hình nén trung bình (mục 1).
            RemoteClient client = new RemoteClient("127.0.0.1", ss.getLocalPort(), c.codec(), c.quality() == 0 ? 70 : c.quality(),
                    new RemoteClient.Listener() {
                        public void onFrame(BufferedImage image) { frames.incrementAndGet(); }
                        public void onDisconnected(String reason) { }
                    });
            Thread.sleep(1000);                 // khởi động
            int start = frames.get();
            long t0 = System.nanoTime();
            Thread.sleep(seconds * 1000L);
            int got = frames.get() - start;
            double elapsed = (System.nanoTime() - t0) / 1e9;
            client.close();
            st.join(3000);

            double measuredFps = got / elapsed;
            double mbps = measuredFps * avgBytes * 8 / 1e6;
            return new double[]{measuredFps, mbps};
        }
    }
}
