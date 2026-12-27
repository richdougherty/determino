import java.util.ArrayList;
import java.util.List;

/** Which waiter a notice is for, of platform threads (p) and virtual ones (v). Each waits before the next one comes. */
public class Newest {
    static final class Room {
        final List<String> out = new ArrayList<>();
        final List<Thread> in = new ArrayList<>();
    }

    static void waits(Room room) {
        String me = Thread.currentThread().getName();
        synchronized (room) {
            try {
                room.wait();
                room.out.add(me);
            } catch (InterruptedException e) {
                room.out.add(me + " was interrupted");
            }
        }
    }

    static Room waiting(String who) throws InterruptedException {
        Room room = new Room();
        for (int i = 0; i < who.length(); i++) {
            Thread.Builder kind = who.charAt(i) == 'v' ? Thread.ofVirtual() : Thread.ofPlatform();
            Thread t = kind.name("" + who.charAt(i) + i).start(() -> waits(room));
            room.in.add(t);
            while (t.getState() != Thread.State.WAITING) Thread.sleep(1);
        }
        return room;
    }

    static void untilThereAre(Room room, int n) throws InterruptedException {
        while (true) {
            synchronized (room) {
                if (room.out.size() == n) return;
            }
            Thread.sleep(1);
        }
    }

    public static void main(String[] args) throws Exception {
        for (String who : new String[] {"pppp", "vvvv", "ppvv", "vvpp"}) {
            Room room = waiting(who);
            for (int n = 1; n <= who.length(); n++) {
                synchronized (room) {
                    room.notify();
                }
                untilThereAre(room, n);
            }
            System.out.println("one notice at a time: " + room.out);
        }
        for (String who : new String[] {"vv", "vp"}) {
            Room room = waiting(who);
            synchronized (room) {
                // The last virtual one, before the notice.
                room.in.get(who.lastIndexOf('v')).interrupt();
                room.notify();
            }
            untilThereAre(room, 2);
            room.out.sort(null);
            System.out.println("one interrupted, then one notice: " + room.out);
        }
        for (String who : new String[] {"pvpv"}) {
            Room room = waiting(who);
            synchronized (room) {
                room.notifyAll();
            }
            untilThereAre(room, 4);
            room.out.sort(null);
            System.out.println("to all: " + room.out);
        }
    }
}
