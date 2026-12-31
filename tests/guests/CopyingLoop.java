/** Copies an array of references that is long enough to be a loop of its own. */
public class CopyingLoop {
    public static void main(String[] args) {
        Object[] from = new Object[5000], to = new Object[5000];
        from[4999] = "last";
        System.arraycopy(from, 0, to, 0, 5000);
        System.out.println(to[4999]);
    }
}
