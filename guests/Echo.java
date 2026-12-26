import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/** Says again what is typed, until "bye", and then ends the process though another thread would go on. */
public class Echo {
    public static void main(String[] args) throws IOException {
        Thread other = new Thread(() -> {
            synchronized (Echo.class) {
                try {
                    Echo.class.wait();
                } catch (InterruptedException e) {
                    System.out.println("interrupted");
                }
            }
        });
        other.start();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        for (String line; !(line = in.readLine()).equals("bye"); ) System.out.println("you said " + line);
        try {
            System.exit(3);
        } finally {
            System.out.println("not reached");
        }
    }
}
