package examples.jdk;
import java.util.concurrent.*; import java.util.concurrent.atomic.*;
public class ExchangerPair {
    public static void main(String[] a) throws Exception {
        Exchanger<String> ex = new Exchanger<>();
        AtomicReference<String> got1 = new AtomicReference<>(), got2 = new AtomicReference<>();
        Thread t1 = new Thread(() -> { try { got1.set(ex.exchange("from1")); } catch (Exception e) { got1.set("ERR"); } });
        Thread t2 = new Thread(() -> { try { got2.set(ex.exchange("from2")); } catch (Exception e) { got2.set("ERR"); } });
        t1.start(); t2.start(); t1.join(); t2.join();
        System.out.println("t1got=" + got1 + " t2got=" + got2);
    }
}
