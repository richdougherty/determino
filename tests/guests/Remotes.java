import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.UnicastRemoteObject;

/** A counter that lives in one JVM and is called from another. */
public class Remotes {
    public interface Counter extends Remote {
        int add(int n) throws RemoteException;
        void fails() throws RemoteException;
    }

    static class Counts implements Counter {
        int sum;
        public synchronized int add(int n) { return sum += n; }
        public void fails() { throw new IllegalStateException("on the server"); }
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("server")) {
            var registry = LocateRegistry.createRegistry(1099);
            registry.rebind("counter", UnicastRemoteObject.exportObject(new Counts(), 0));
            System.out.println("bound");
            return;
        }
        while (true) {
            try {
                var c = (Counter) LocateRegistry.getRegistry(args[1], 1099).lookup("counter");
                System.out.println(c.add(2) + " " + c.add(3));
                try { c.fails(); } catch (IllegalStateException e) { System.out.println(e.getMessage()); }
                return;
            } catch (java.rmi.ConnectException | java.rmi.NotBoundException e) {
                System.out.println("not yet"); Thread.sleep(100);
            }
        }
    }
}
