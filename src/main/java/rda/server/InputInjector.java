package rda.server;

import rda.network.Message;

import java.awt.AWTException;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.event.InputEvent;

/** Thực thi sự kiện chuột và bàn phím trên Server bằng java.awt.Robot. */
public final class InputInjector implements InputSink {

    private final Robot robot;
    private final Rectangle bounds;

    public InputInjector() throws AWTException {
        GraphicsDevice device = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        this.bounds = device.getDefaultConfiguration().getBounds();
        this.robot = new Robot(device);
    }

    @Override
    public synchronized void mouse(Message.Mouse e) {
        int sx = bounds.x + e.x();
        int sy = bounds.y + e.y();
        switch (e.action()) {
            case MOVE -> robot.mouseMove(sx, sy);
            case PRESS -> {
                robot.mouseMove(sx, sy);
                int mask = buttonMask(e.button());
                if (mask != 0) robot.mousePress(mask);
            }
            case RELEASE -> {
                robot.mouseMove(sx, sy);
                int mask = buttonMask(e.button());
                if (mask != 0) robot.mouseRelease(mask);
            }
        }
    }

    @Override
    public synchronized void key(Message.Key e) {
        try {
            if (e.action() == Message.KeyAction.PRESS) robot.keyPress(e.keyCode());
            else robot.keyRelease(e.keyCode());
        } catch (IllegalArgumentException unsupported) {
            // Mã phím không có trên bàn phím của Server: bỏ qua.
        }
    }

    private static int buttonMask(int button) {
        return switch (button) {
            case 1 -> InputEvent.BUTTON1_DOWN_MASK;
            case 2 -> InputEvent.BUTTON2_DOWN_MASK;
            case 3 -> InputEvent.BUTTON3_DOWN_MASK;
            default -> 0;
        };
    }
}
