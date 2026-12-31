package rda.server;

import rda.network.Message;

/** Nơi nhận sự kiện điều khiển từ Client. Tách riêng để kiểm thử không cần Robot. */
public interface InputSink {
    void mouse(Message.Mouse event);

    void key(Message.Key event);
}
