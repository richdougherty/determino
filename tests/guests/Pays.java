import java.io.*;
import java.net.*;

public class Pays {
    static String ask(String[] server, String words) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try (Socket socket = new Socket(server[0], Integer.parseInt(server[1]))) {
                socket.setSoTimeout(1000);
                socket.getOutputStream().write((words + "\n").getBytes());
                String answer = new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine();
                if (answer == null) throw new EOFException("no answer");
                return answer;
            } catch (IOException e) {
                if (attempt == 3) throw e;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("price: " + ask(args, "price"));
        System.out.println("pay: " + ask(args, "pay 100"));
        System.out.println("price: " + ask(args, "price"));
    }
}
