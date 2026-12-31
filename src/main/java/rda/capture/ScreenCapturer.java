package rda.capture;

import java.awt.AWTException;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.image.BufferedImage;

/** Chụp màn hình chính bằng java.awt.Robot. */
public final class ScreenCapturer implements FrameSource {

    private final Robot robot;
    private final Rectangle bounds;

    public ScreenCapturer() throws AWTException {
        GraphicsDevice device = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        this.bounds = device.getDefaultConfiguration().getBounds();
        this.robot = new Robot(device);
    }

    @Override
    public BufferedImage capture() {
        return robot.createScreenCapture(bounds);
    }

    /** Vùng màn hình được chụp, dùng để quy đổi tọa độ chuột. */
    public Rectangle bounds() {
        return bounds;
    }
}
