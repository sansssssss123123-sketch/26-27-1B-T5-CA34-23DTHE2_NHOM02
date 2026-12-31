package rda.network;

import java.io.IOException;

/** Phương pháp nén khung hình. */
public enum Codec {
    GZIP(1),
    JPEG(2);

    private final int id;

    Codec(int id) {
        this.id = id;
    }

    public int id() {
        return id;
    }

    public static Codec fromId(int id) throws IOException {
        for (Codec c : values()) {
            if (c.id == id) return c;
        }
        throw new IOException("Mã nén không hợp lệ: " + id);
    }
}
