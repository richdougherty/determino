package examples;

/**
 * Exits with the status its argument gives: 300 is 44 to a process's parent, 256 is 0. A class of its own, not in
 * rewritten-bytes-examples.txt, so that RewrittenBytesTest's digests stay as recorded.
 */
public class ExitsWith {
    public static void main(String[] args) {
        System.exit(Integer.parseInt(args[0]));
    }
}
