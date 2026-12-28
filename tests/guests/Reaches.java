import java.net.InetAddress;

/** Whether the machines with these names answer. */
public class Reaches {
    public static void main(String[] args) throws Exception {
        InetAddress itself = InetAddress.getByName("127.0.0.1");
        System.out.println("itself: " + itself.isReachable(1000));
        for (String name : args) System.out.println(name + ": " + InetAddress.getByName(name).isReachable(2000));
    }
}
