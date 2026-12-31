package rda.server;

import rda.capture.FrameEncoder;
import rda.capture.FrameSource;
import rda.network.Message;
import rda.network.MessageCodec;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Server: chấp nhận một Client tại một thời điểm.
 * Ba luồng trong một phiên:
 *  - producer: chụp và nén khung hình theo chu kỳ, đặt vào hàng đợi;
 *  - sender:   lấy khung hình từ hàng đợi và gửi đi;
 *  - luồng gọi (reader): đọc sự kiện từ Client và thực thi.
 * Hàng đợi chỉ giữ tối đa 2 khung hình; khi đầy thì bỏ khung cũ để luôn gửi trạng thái mới nhất.
 */
public final class RemoteServer {

    private final int port;
    private final FrameSource source;
    private final InputSink sink;
    private final int fps;
    private final Consumer<String> log;

    public RemoteServer(int port, FrameSource source, InputSink sink, int fps, Consumer<String> log) {
        this.port = port;
        this.source = source;
        this.sink = sink;
        this.fps = Math.max(1, fps);
        this.log = log;
    }

    /** Lắng nghe liên tục trên cổng đã cấu hình. */
    public void serveForever() throws IOException {
        try (ServerSocket ss = new ServerSocket(port)) {
            log.accept("Đang lắng nghe trên cổng " + ss.getLocalPort());
            while (true) {
                serveOne(ss);
            }
        }
    }

    /** Phục vụ đúng một phiên với Client kế tiếp. Dùng cho kiểm thử. */
    public void serveOne(ServerSocket ss) throws IOException {
        try (Socket socket = ss.accept()) {
            log.accept("Client kết nối: " + socket.getRemoteSocketAddress());
            try {
                session(socket);
            } catch (IOException e) {
                log.accept("Phiên kết thúc: " + e.getMessage());
            }
            log.accept("Client đã ngắt kết nối");
        }
    }

    private void session(Socket socket) throws IOException {
        socket.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 16));

        Message first = MessageCodec.read(in);
        if (!(first instanceof Message.Hello hello)) {
            throw new IOException("Thiếu thông điệp HELLO");
        }
        if (hello.version() != MessageCodec.PROTOCOL_VERSION) {
            throw new IOException("Phiên bản giao thức không khớp: " + hello.version());
        }

        AtomicBoolean running = new AtomicBoolean(true);
        BlockingQueue<Message.Frame> queue = new ArrayBlockingQueue<>(2);
        FrameEncoder encoder = new FrameEncoder(hello.codec(), hello.jpegQuality());
        ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "rda-worker");
            t.setDaemon(true);
            return t;
        });

        Runnable stopAll = () -> {
            running.set(false);
            try { socket.close(); } catch (IOException ignored) { }
        };

        try {
            pool.submit(() -> produce(encoder, queue, running, stopAll));
            pool.submit(() -> send(out, queue, running, stopAll));

            while (true) {
                Message m = MessageCodec.read(in);
                if (m instanceof Message.Mouse mouse) {
                    sink.mouse(mouse);
                } else if (m instanceof Message.Key key) {
                    sink.key(key);
                } else if (m instanceof Message.Bye) {
                    return;
                }
            }
        } finally {
            running.set(false);
            pool.shutdownNow();
            encoder.close();
        }
    }

    private void produce(FrameEncoder encoder, BlockingQueue<Message.Frame> queue,
                         AtomicBoolean running, Runnable stopAll) {
        long periodMs = 1000L / fps;
        try {
            while (running.get()) {
                long start = System.nanoTime();
                Message.Frame frame = encoder.encode(source.capture());
                if (!queue.offer(frame)) {
                    queue.poll();          // bỏ khung cũ
                    queue.offer(frame);
                }
                long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                long sleep = periodMs - elapsedMs;
                if (sleep > 0) Thread.sleep(sleep);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (running.get()) log.accept("Lỗi chụp/nén: " + e);
            stopAll.run();
        }
    }

    private void send(DataOutputStream out, BlockingQueue<Message.Frame> queue,
                      AtomicBoolean running, Runnable stopAll) {
        try {
            while (running.get()) {
                Message.Frame frame = queue.poll(100, TimeUnit.MILLISECONDS);
                if (frame != null) {
                    MessageCodec.write(out, frame);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (running.get()) log.accept("Lỗi gửi: " + e.getMessage());
            stopAll.run();
        }
    }
}
