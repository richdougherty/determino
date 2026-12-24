package examples.jdk;

/**
 * A static declared in a superclass or superinterface, used through a subclass's name ({@code Sub.inherited()}):
 * only the class that declares it is initialised, not {@code Sub} (JLS 12.4.1).
 */
public final class InheritedStatics {
    private InheritedStatics() {}

    static final StringBuilder initialised = new StringBuilder();

    static String initialised(String name) {
        initialised.append(name).append(' ');
        return name;
    }

    static class Base {
        static int count = 10;

        static {
            initialised("Base");
        }

        static int inherited() {
            return ++count;
        }
    }

    interface Marker {}

    interface Named {
        String NAME = initialised("Named");
    }

    static final class Sub extends Base implements Marker, Named {
        static {
            initialised("Sub");
        }
    }

    /**
     * The classes initialised by the uses through {@code Sub}, then after {@code new Sub()}, and the count {@code Sub}
     * read first: "Base Named | Base Named Sub, first 10".
     */
    public static String throughTheSubclass() {
        int first = Sub.count;
        Sub.count = first + Sub.inherited() + Sub.NAME.length();
        String before = initialised.toString().trim();
        new Sub();
        return before + " | " + initialised.toString().trim() + ", first " + first;
    }
}
