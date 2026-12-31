package rda.capture;

import rda.network.Codec;
import rda.network.Message;

import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.*;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Nén và giải nén khung hình.
 * GZIP: nén không mất dữ liệu trên dữ liệu điểm ảnh BGR thô, dùng mức nén nhanh.
 * JPEG: nén có mất dữ liệu, chất lượng cấu hình được (1–100).
 * Instance không dùng đồng thời từ nhiều luồng.
 */
public final class FrameEncoder implements AutoCloseable {

    private final Codec codec;
    private final float jpegQuality;
    private final ImageWriter jpegWriter;

    public FrameEncoder(Codec codec, int jpegQuality) {
        this.codec = codec;
        this.jpegQuality = Math.max(1, Math.min(100, jpegQuality)) / 100f;
        this.jpegWriter = (codec == Codec.JPEG) ? ImageIO.getImageWritersByFormatName("jpeg").next() : null;
    }

    public Message.Frame encode(BufferedImage source) throws IOException {
        BufferedImage img = toBgr(source);
        byte[] data = (codec == Codec.GZIP) ? encodeGzip(img) : encodeJpeg(img);
        return new Message.Frame(img.getWidth(), img.getHeight(), codec, data);
    }

    private static byte[] encodeGzip(BufferedImage img) throws IOException {
        byte[] raw = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
        ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length / 4);
        try (GZIPOutputStream gz = new FastGzipOutputStream(bos)) {
            gz.write(raw);
        }
        return bos.toByteArray();
    }

    private byte[] encodeJpeg(BufferedImage img) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageWriteParam param = jpegWriter.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(jpegQuality);
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
            jpegWriter.setOutput(ios);
            jpegWriter.write(null, new javax.imageio.IIOImage(img, null, null), param);
        }
        return bos.toByteArray();
    }

    /** Giải nén một khung hình nhận từ mạng về BufferedImage. */
    public static BufferedImage decode(Message.Frame f) throws IOException {
        if (f.codec() == Codec.GZIP) {
            int expected = f.width() * f.height() * 3;
            byte[] raw = new byte[expected];
            try (DataInputStream in = new DataInputStream(
                    new GZIPInputStream(new ByteArrayInputStream(f.data()), 1 << 16))) {
                in.readFully(raw);
            }
            BufferedImage img = new BufferedImage(f.width(), f.height(), BufferedImage.TYPE_3BYTE_BGR);
            System.arraycopy(raw, 0, ((DataBufferByte) img.getRaster().getDataBuffer()).getData(), 0, expected);
            return img;
        }
        BufferedImage img = javax.imageio.ImageIO.read(new ByteArrayInputStream(f.data()));
        if (img == null) throw new IOException("Không giải mã được JPEG");
        return img;
    }

    /** Chuyển về TYPE_3BYTE_BGR để đảm bảo dữ liệu thô đúng định dạng. */
    private static BufferedImage toBgr(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_3BYTE_BGR) return src;
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    @Override
    public void close() {
        if (jpegWriter != null) jpegWriter.dispose();
    }

    /** GZIPOutputStream với mức nén nhanh, ưu tiên tốc độ hơn tỷ lệ nén. */
    private static final class FastGzipOutputStream extends GZIPOutputStream {
        FastGzipOutputStream(OutputStream out) throws IOException {
            super(out, 1 << 16);
            def.setLevel(Deflater.BEST_SPEED);
        }
    }
}
