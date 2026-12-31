package rda.server;

import rda.capture.ScreenCapturer;

/**
 * Chạy Server trên máy cần được điều khiển.
 * Cách dùng: java rda.server.ServerMain [cổng=5900] [fps=15]
 */
public final class ServerMain {

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 5900;
        int fps = args.length > 1 ? Integer.parseInt(args[1]) : 15;

        System.out.println("CẢNH BÁO: Server cho phép người khác xem và điều khiển máy này.");
        System.out.println("Đường truyền KHÔNG được mã hóa và KHÔNG có xác thực. Chỉ dùng trong mạng LAN tin cậy.");

        ScreenCapturer capturer = new ScreenCapturer();
        InputInjector injector = new InputInjector();
        new RemoteServer(port, capturer, injector, fps, System.out::println).serveForever();
    }
}
