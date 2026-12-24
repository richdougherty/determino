package nz.rd.determino.jdi;

/** Prints the system property {@code message}, for {@link JdiDriverTest} to see what options a launched JVM got. */
public class JdiProperty {
    public static void main(String[] args) {
        System.out.println("message=" + System.getProperty("message"));
    }
}
