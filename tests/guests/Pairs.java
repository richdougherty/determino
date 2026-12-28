/** Strings are UTF-16, also where that isn't Unicode: half of a pair of surrogates, and code points of no character. */
public class Pairs {
    static final String[] ALL = {
        "\ud800", "\udc00", "a\udbffb", "\udc00\ud800", "\ud83d\ude00", "\udbff\udfff", "\udbff\udfff\ud800", "\udb80\udc00",
        "\udbff\udfff\udb80\udc00", "\uffff\0", "\ue000",
    };

    static String hex(String s) {
        StringBuilder b = new StringBuilder();
        s.chars().forEach(c -> b.append(' ').append(Integer.toHexString(c)));
        return b.toString();
    }

    public static void main(String[] args) {
        for (String s : ALL) {
            String made = new String(s.toCharArray());
            System.out.println(s.length() + hex(s) + " " + (made.intern() == s) + " " + s.equals(made));
        }
        String half = new String(new char[] {'x', '\ud900'});
        System.out.println(half.intern() == new String(half).intern());
    }
}
