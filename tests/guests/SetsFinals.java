/** Constructors of classes with final and volatile fields, some of which store to none of them. */
public class SetsFinals {
    final int a;
    int b;

    SetsFinals(int a, boolean isSmall) {
        if (isSmall) {
            return0();
        }
        this.a = a;
    }

    /** The other one stores to the final field. */
    SetsFinals() {
        this(1, true);
        b = 2;
    }

    void return0() {
    }

    static class Task {
        final static int COUNT = Integer.getInteger("none", 3);
        int id;
        volatile boolean done;

        Task(int id) {
            this.id = id;
        }

        Task(boolean done) {
            this.done = done;
        }
    }

    public static void main(String[] args) {
        SetsFinals s = new SetsFinals();
        System.out.println(s.a + s.b + new Task(4).id + Task.COUNT + " " + new Task(true).done);
    }
}
