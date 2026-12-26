import java.lang.annotation.*;
import java.util.*;

/** Annotations asked for at run time. */
public class Notes {
    enum Level { LOW, HIGH }

    @Retention(RetentionPolicy.RUNTIME)
    @interface Inner { int value() default 7; }

    @Retention(RetentionPolicy.RUNTIME)
    @Inherited
    @interface Note {
        String name();
        int count() default 3;
        long big() default 1L << 40;
        double part() default 0.25;
        float half() default 0.5f;
        char letter() default 'n';
        byte small() default 1;
        boolean yes() default true;
        Class<?> type() default Object.class;
        Level level() default Level.LOW;
        String[] all() default {"a", "b"};
        int[] none() default {};
        Inner inner() default @Inner;
        Inner[] more() default {@Inner(1), @Inner(2)};
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(Tags.class)
    @interface Tag { String value(); }

    @Retention(RetentionPolicy.RUNTIME)
    @interface Tags { Tag[] value(); }

    @interface Unseen {}

    @Note(name = "the class", level = Level.HIGH, type = int[].class, inner = @Inner(9))
    static class Noted {
        @Deprecated(since = "1", forRemoval = true) int field;
        @Note(name = "same") int one;
        @Note(name = "same") int two;
        @Tag("x") @Tag("y") void method(@Inner(5) String a, int b, @Note(name = "parameter") @Inner Object c) {}
        @Inner Noted() {}
        @Unseen void plain() {}
    }

    static class Below extends Noted {}

    public static void main(String[] args) throws Exception {
        Note n = Noted.class.getAnnotation(Note.class);
        // Not the text of a Note: its order is that of the methods, which nothing promises.
        System.out.println(n.toString().length());
        System.out.println(n.name() + n.count() + n.big() + n.part() + n.half() + n.letter() + n.small() + n.yes());
        System.out.println(n.type() + " " + n.level() + " " + Arrays.toString(n.all()) + n.none().length + n.inner().value() + n.more()[1]);
        System.out.println(n.annotationType() + " " + (n == Noted.class.getAnnotation(Note.class)));
        System.out.println(Arrays.toString(Noted.class.getDeclaredField("field").getAnnotations()));
        Note one = Noted.class.getDeclaredField("one").getAnnotation(Note.class);
        Note two = Noted.class.getDeclaredField("two").getAnnotation(Note.class);
        System.out.println(one.equals(two) + " " + (one.hashCode() == two.hashCode()) + " " + one.equals(n));
        var m = Noted.class.getDeclaredMethod("method", String.class, int.class, Object.class);
        System.out.println(m.getAnnotation(Tag.class) + " " + Arrays.toString(m.getAnnotationsByType(Tag.class)));
        for (Annotation[] of : m.getParameterAnnotations()) System.out.println(of.length + " " + (of.length == 0 ? "" : of[of.length - 1]));
        System.out.println(Noted.class.getDeclaredConstructor().getAnnotation(Inner.class).value());
        System.out.println(Noted.class.getDeclaredMethod("plain").getAnnotations().length);
        System.out.println(Below.class.getAnnotation(Note.class).name() + " " + Below.class.getDeclaredAnnotations().length);
        System.out.println(Note.class.getMethod("big").getDefaultValue() + " " + Inner.class.getMethod("value").getDefaultValue());
        System.out.println(FunctionalInterface.class.isAnnotationPresent(Documented.class) + " " + Runnable.class.getAnnotations().length);
    }
}
