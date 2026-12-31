package rda.capture;

import java.awt.image.BufferedImage;

/** Nguồn khung hình. Tách riêng để kiểm thử được mà không cần màn hình thật. */
public interface FrameSource {
    BufferedImage capture();
}
