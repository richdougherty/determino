/** Who asks for another thread's stack halts it for a moment, and sees all that it stored before. */
public class LookedAt {
    static int x;
    static boolean goesOn = true;

    static void stands() {
        while (goesOn) { }
    }

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> {
            x = 1;
            stands();
        });
        a.start();
        StackTraceElement[] of;
        do { of = a.getStackTrace(); } while (of.length == 0 || !of[0].getMethodName().equals("stands"));
        System.out.println(x);
        goesOn = false;
        a.join();
    }
}
