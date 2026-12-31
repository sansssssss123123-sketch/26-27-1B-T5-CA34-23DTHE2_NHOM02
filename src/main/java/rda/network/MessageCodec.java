package rda.network;

import java.io.*;

/**
 * Đóng gói và giải mã thông điệp trên luồng TCP.
 * Khuôn dạng: [1 byte kiểu][4 byte độ dài nội dung, big-endian][nội dung].
 */
public final class MessageCodec {

    public static final int PROTOCOL_VERSION = 1;
    /** Giới hạn kích thước một thông điệp, tránh cấp phát bộ nhớ quá lớn khi dữ liệu hỏng. */
    public static final int MAX_PAYLOAD = 32 * 1024 * 1024;

    private static final byte T_HELLO = 1;
    private static final byte T_FRAME = 2;
    private static final byte T_MOUSE = 3;
    private static final byte T_KEY = 4;
    private static final byte T_BYE = 5;

    private MessageCodec() {}

    public static void write(DataOutputStream out, Message msg) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        byte type;
        if (msg instanceof Message.Hello h) {
            type = T_HELLO;
            d.writeInt(h.version());
            d.writeByte(h.codec().id());
            d.writeByte(h.jpegQuality());
        } else if (msg instanceof Message.Frame f) {
            type = T_FRAME;
            d.writeInt(f.width());
            d.writeInt(f.height());
            d.writeByte(f.codec().id());
            d.write(f.data());
        } else if (msg instanceof Message.Mouse m) {
            type = T_MOUSE;
            d.writeByte(m.action().ordinal());
            d.writeInt(m.x());
            d.writeInt(m.y());
            d.writeByte(m.button());
        } else if (msg instanceof Message.Key k) {
            type = T_KEY;
            d.writeByte(k.action().ordinal());
            d.writeInt(k.keyCode());
        } else if (msg instanceof Message.Bye) {
            type = T_BYE;
        } else {
            throw new IOException("Thông điệp không xác định: " + msg);
        }
        d.flush();
        byte[] payload = bos.toByteArray();
        if (payload.length > MAX_PAYLOAD) {
            throw new IOException("Thông điệp quá lớn: " + payload.length + " byte");
        }
        out.writeByte(type);
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    public static Message read(DataInputStream in) throws IOException {
        byte type = in.readByte();
        int len = in.readInt();
        if (len < 0 || len > MAX_PAYLOAD) {
            throw new IOException("Độ dài thông điệp không hợp lệ: " + len);
        }
        byte[] payload = new byte[len];
        in.readFully(payload);
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
        switch (type) {
            case T_HELLO: {
                int version = d.readInt();
                Codec codec = Codec.fromId(d.readUnsignedByte());
                int quality = d.readUnsignedByte();
                return new Message.Hello(version, codec, quality);
            }
            case T_FRAME: {
                int w = d.readInt();
                int h = d.readInt();
                Codec codec = Codec.fromId(d.readUnsignedByte());
                byte[] data = d.readAllBytes();
                return new Message.Frame(w, h, codec, data);
            }
            case T_MOUSE: {
                Message.MouseAction a = enumAt(Message.MouseAction.values(), d.readUnsignedByte());
                return new Message.Mouse(a, d.readInt(), d.readInt(), d.readUnsignedByte());
            }
            case T_KEY: {
                Message.KeyAction a = enumAt(Message.KeyAction.values(), d.readUnsignedByte());
                return new Message.Key(a, d.readInt());
            }
            case T_BYE:
                return new Message.Bye();
            default:
                throw new IOException("Kiểu thông điệp không hợp lệ: " + type);
        }
    }

    private static <E> E enumAt(E[] values, int index) throws IOException {
        if (index < 0 || index >= values.length) throw new IOException("Giá trị enum không hợp lệ: " + index);
        return values[index];
    }
}
