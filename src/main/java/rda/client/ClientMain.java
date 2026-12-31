package rda.client;

import rda.network.Codec;

import javax.swing.*;

/**
 * Chạy Client trên máy người điều khiển.
 * Cách dùng: java rda.client.ClientMain <host> [cổng=5900] [gzip|jpeg=jpeg] [chất lượng JPEG=70]
 */
public final class ClientMain {

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Cách dùng: java rda.client.ClientMain <host> [cổng] [gzip|jpeg] [chất lượng]");
            System.exit(2);
        }
        String host = args[0];
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 5900;
        Codec codec = args.length > 2 && args[2].equalsIgnoreCase("gzip") ? Codec.GZIP : Codec.JPEG;
        int quality = args.length > 3 ? Integer.parseInt(args[3]) : 70;

        ViewerFrame viewer = new ViewerFrame("Remote Desktop – " + host + ":" + port);
        try {
            RemoteClient client = new RemoteClient(host, port, codec, quality, viewer);
            viewer.attach(client);
        } catch (Exception e) {
            System.err.println("Không kết nối được tới " + host + ":" + port + " – " + e.getMessage());
            System.exit(1);
        }
        SwingUtilities.invokeLater(() -> viewer.setVisible(true));
    }
}
