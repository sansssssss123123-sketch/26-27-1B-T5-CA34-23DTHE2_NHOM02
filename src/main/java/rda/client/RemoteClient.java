package rda.client;

import rda.capture.FrameEncoder;
import rda.network.Codec;
import rda.network.Message;
import rda.network.MessageCodec;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Kết nối tới Server, nhận khung hình ở luồng nền và gửi sự kiện điều khiển.
 * Mọi thao tác ghi ra socket được đồng bộ hóa trên luồng ghi.
 */
public final class RemoteClient implements AutoCloseable {

    /** Nhận khung hình đã giải mã và sự kiện ngắt kết nối. Gọi từ luồng nền, không phải luồng giao diện. */
    public interface Listener {
        void onFrame(BufferedImage image);

        void onDisconnected(String reason);
    }

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final Listener listener;
    private volatile boolean closed = false;

    public RemoteClient(String host, int port, Codec codec, int jpegQuality, Listener listener) throws IOException {
        this.listener = listener;
        this.socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(host, port), 5000);
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 1 << 12));
        send(new Message.Hello(MessageCodec.PROTOCOL_VERSION, codec, jpegQuality));

        Thread reader = new Thread(this::readLoop, "rda-client-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void readLoop() {
        String reason = "Server đã đóng kết nối";
        try {
            while (!closed) {
                Message m = MessageCodec.read(in);
                if (m instanceof Message.Frame f) {
                    listener.onFrame(FrameEncoder.decode(f));
                } else if (m instanceof Message.Bye) {
                    break;
                }
            }
        } catch (IOException e) {
            if (!closed) reason = e.getMessage();
        } finally {
            if (!closed) listener.onDisconnected(reason);
            close();
        }
    }

    public void send(Message m) throws IOException {
        synchronized (out) {
            MessageCodec.write(out, m);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            synchronized (out) {
                MessageCodec.write(out, new Message.Bye());
            }
        } catch (IOException ignored) {
            // Kết nối có thể đã đứt, bỏ qua.
        }
        try { socket.close(); } catch (IOException ignored) { }
    }
}
