/** Whether assertions are on, and how large the heap may get. */
public class Asserts {
    public static void main(String[] args) {
        boolean on = false;
        assert on = true;
        System.out.println(on + " " + Asserts.class.desiredAssertionStatus() + " " + String.class.desiredAssertionStatus());
        System.out.println(Runtime.getRuntime().maxMemory() >> 20);
        System.out.println(System.getProperty("given"));
    }
}
