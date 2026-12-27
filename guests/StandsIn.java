import java.util.function.*;

/** What the classes of lambdas say of themselves, and one that is made for another's loader by the JDK's Unsafe. */
public class StandsIn {
    static class Made {
        public String toString() {
            return "made";
        }
    }

    static void tells(String what, Object o) {
        Class<?> c = o.getClass();
        System.out.println(what + ": " + c.getName().replaceAll("/.*", "") + ", " + c.getPackageName() + ", "
                + (c.getClassLoader() == StandsIn.class.getClassLoader()) + ", " + c.getModule().isNamed() + ", " + c.isHidden() + ", "
                + java.util.Arrays.toString(c.getInterfaces()) + ", " + c.getModifiers() + ", " + c.getNestHost());
    }

    public static void main(String[] args) throws Exception {
        Function<String, Integer> ofText = String::length;
        Supplier<Object> makes = Object::new;
        Function<Object, String> own = o -> "own";
        Runnable takes = args::clone;
        tells("a method of String", ofText);
        tells("a constructor of Object", makes);
        tells("its own", own);
        tells("one that takes something along", takes);
        byte[] b = StandsIn.class.getResourceAsStream("StandsIn$Made.class").readAllBytes();
        ClassLoader l = new ClassLoader(null) {
        };
        Class<?> c = jdk.internal.misc.Unsafe.getUnsafe().defineClass(null, b, 0, b.length, l, null);
        System.out.println(c.getName() + ", " + (c.getClassLoader() == l) + ", " + (c == l.loadClass("StandsIn$Made")));
        c = jdk.internal.misc.Unsafe.getUnsafe().defineClass("StandsIn$Made", b, 0, b.length, null, null);
        System.out.println(c.getName() + ", " + c.getClassLoader());
        System.out.println(new java.awt.image.BufferedImage(4, 4, 1).getRGB(1, 1));
    }
}
