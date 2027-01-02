/**
 * Interns so many texts that nothing keeps, has the heap collected, and then says whether a text that was interned
 * before a class with the constant "later-7" was loaded is that constant: it is the same text if there is one
 * argument.
 */
public class InternsMany {
    static class Later {
        static final String TEXT = "later-7";

        static String text() {
            return TEXT;
        }
    }

    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        String kept = ("later-" + (6 + args.length)).intern();
        int sum = 0;
        for (int i = 0; i < count; i++) {
            sum += ("text " + i).intern().length();
        }
        System.gc();
        System.out.println("interned " + count + " of " + sum);
        System.gc();
        System.out.println(kept == Later.text());
        System.out.println(("text " + 1).intern() == ("text " + 1).intern());
    }
}
