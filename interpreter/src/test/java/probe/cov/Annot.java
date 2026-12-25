package probe.cov;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Annotations read by reflection. */
public class Annot {
    @Retention(RetentionPolicy.RUNTIME) @interface Mark { int value() default 7; }
    @Mark(3) public void marked() {}
    public void plain() {}

    public static Object run() throws Exception {
        return "" + Annot.class.getMethod("marked").isAnnotationPresent(Mark.class) + Annot.class.getMethod("plain").isAnnotationPresent(Mark.class)
            + Annot.class.getMethod("marked").getAnnotation(Mark.class).value();
    }
}
