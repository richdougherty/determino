/** Objects that another thread sees before their constructor is over, and one that it sees after that. */
public class Escapes {
    static volatile Early early;
    static Late late;
    static Done done;

    static class Early {
        final int limit;

        Early() {
            early = this;
            pause();
            limit = 7;
        }
    }

    static class Late {
        final int limit;

        Late() {
            limit = 7;
            late = this;
            pause();
        }
    }

    static class Done {
        final int limit;

        Done() {
            limit = 7;
        }
    }

    static void pause() {}

    static void read() {
        Early e = early;
        Late l = late;
        Done d = done;
        System.out.println((e == null ? "-" : e.limit) + " " + (l == null ? "-" : l.limit) + " " + (d == null ? "-" : d.limit));
    }

    public static void main(String[] args) {
        new Thread(Escapes::read, "reader").start();
        done = new Done();
        new Early();
        new Late();
    }
}
