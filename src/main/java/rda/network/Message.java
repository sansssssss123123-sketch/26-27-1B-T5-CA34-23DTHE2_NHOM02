package rda.network;

/**
 * Các thông điệp của giao thức ứng dụng.
 * Chiều Client → Server: Hello, Mouse, Key, Bye.
 * Chiều Server → Client: Frame, Bye.
 */
public sealed interface Message
        permits Message.Hello, Message.Frame, Message.Mouse, Message.Key, Message.Bye {

    /** Client mở phiên: phiên bản giao thức, phương pháp nén và chất lượng JPEG (1–100). */
    record Hello(int version, Codec codec, int jpegQuality) implements Message {}

    /** Một khung hình đã nén. */
    record Frame(int width, int height, Codec codec, byte[] data) implements Message {}

    /** Sự kiện chuột. x, y là tọa độ trên màn hình Server. button: 1 trái, 2 giữa, 3 phải. */
    record Mouse(MouseAction action, int x, int y, int button) implements Message {}

    /** Sự kiện phím, keyCode là mã VK_ của java.awt.event.KeyEvent. */
    record Key(KeyAction action, int keyCode) implements Message {}

    /** Kết thúc phiên. */
    record Bye() implements Message {}

    enum MouseAction { MOVE, PRESS, RELEASE }

    enum KeyAction { PRESS, RELEASE }
}
