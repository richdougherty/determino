/** Characters and lengths of strings of one and of two bytes for each, and indices that there are none at. */
public class CharsAt {
    public static void main(String[] args) {
        for (String s : new String[] {"", "a", "caf\u00e9 \u00ff\u0080", "\u20ac1 \ud83d\ude00", "\u0100"}) {
            StringBuilder all = new StringBuilder().append(s.length()).append(':');
            for (int i = 0; i < s.length(); i++) {
                all.append(' ').append((int) s.charAt(i));
            }
            System.out.println(all);
            for (int i : new int[] {-1, s.length(), Integer.MAX_VALUE, Integer.MIN_VALUE}) {
                try {
                    System.out.println(s.charAt(i));
                } catch (StringIndexOutOfBoundsException e) {
                    System.out.println(e.getMessage() + " in " + e.getStackTrace()[0].getMethodName());
                }
            }
        }
        System.out.println(eight("letters!"));
    }

    static int eight(String s) {
        int sum = 0;
        for (int i = 0; i < 8; i++) {
            sum += s.charAt(i);
        }
        return sum + s.length();
    }
}
