/** Comes to something that isn't modelled, after a line that is. */
public class Launches {
    public static void main(String[] args) throws Exception {
        System.out.println("before");
        System.out.println(new ProcessBuilder("true").start().pid() > 0 ? "yes" : "no");
    }
}
