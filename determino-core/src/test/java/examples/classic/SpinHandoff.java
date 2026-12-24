package examples.classic;

/**
 * One thread spins until another sets a flag: with {@code Thread.onSpinWait} ("hint"), or a bare
 * volatile spin ("bare"). Under strict priorities the spinner, if it ranks higher, would spin
 * forever; a real OS preempts it.
 */
public final class SpinHandoff {
    private static volatile boolean flag;
    private static volatile int work;

    public static String scenario(String mode) throws InterruptedException {
        flag = false;
        Thread spinner = new Thread(() -> {
            while (!flag) {
                if (mode.equals("hint")) {
                    Thread.onSpinWait();
                }
            }
        }, "spinner");
        Thread setter = new Thread(() -> {
            for (int i = 0; i < 5; i++) {
                work++;
            }
            flag = true;
        }, "setter");
        spinner.start();
        setter.start();
        spinner.join();
        setter.join();
        return "done";
    }
}
