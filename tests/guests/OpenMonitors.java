import java.io.InputStream;

/** Methods whose monitors aren't balanced, as some compilers for the JVM make them: javac's code without its exits. */
public class OpenMonitors {
    public static class Blocks {
        public static int returns(Object lock) {
            synchronized (lock) {
                return 1;
            }
        }

        public static int throwsOut(Object lock) {
            synchronized (lock) {
                throw new IllegalArgumentException("its own");
            }
        }

        public static int two(Object lock, Object other) {
            synchronized (lock) {
                synchronized (other) {
                    return 2;
                }
            }
        }
    }

    /** Each `monitorexit` that follows the load of a local becomes a `pop`. */
    static class Changed extends ClassLoader {
        Class<?> blocks() throws Exception {
            try (InputStream in = OpenMonitors.class.getResourceAsStream("OpenMonitors$Blocks.class")) {
                byte[] bytes = in.readAllBytes();
                for (int i = 1; i < bytes.length; i++) {
                    if (bytes[i] == (byte) 0xc3 && bytes[i - 1] >= 0x2a && bytes[i - 1] <= 0x2d) {
                        bytes[i] = 0x57;
                    }
                }
                return defineClass("OpenMonitors$Blocks", bytes, 0, bytes.length);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Class<?> blocks = new Changed().blocks();
        Object lock = new Object(), other = new Object();
        for (String name : new String[] {"returns", "throwsOut", "two"}) {
            Class<?>[] types = name.equals("two") ? new Class<?>[] {Object.class, Object.class} : new Class<?>[] {Object.class};
            Object[] given = name.equals("two") ? new Object[] {lock, other} : new Object[] {lock};
            try {
                System.out.println(name + " " + blocks.getMethod(name, types).invoke(null, given));
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable t = e.getCause();
                System.out.println(name + " " + t + " in " + t.getStackTrace()[0].getMethodName());
            }
            System.out.println(Thread.holdsLock(lock) + " " + Thread.holdsLock(other));
        }
    }
}
