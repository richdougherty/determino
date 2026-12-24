package examples.reuse;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * An annotation whose values are enum constants, one given and one by default: what the JDK keeps on the classes
 * (their annotations, the annotation type's defaults) must be this run's constants, not the run's before.
 */
@Annotated.Tag(Annotated.Mode.ON)
public class Annotated {
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Tag {
        Mode value();

        Mode other() default Mode.OFF;
    }

    public enum Mode {
        ON,
        OFF
    }

    public static void main(String[] args) {
        Tag t = Annotated.class.getAnnotation(Tag.class);
        System.out.println((t.value() == Mode.ON) + " " + (t.other() == Mode.OFF));
    }
}
