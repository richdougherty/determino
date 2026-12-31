/** Constants that aren't all of Latin letters, before anything else has made such a String. */
class WideTexts {
    public static void main(String[] args) {
        String s = "\u0416x\u4e00";
        int hash = s.hashCode(), length = s.length(), found = s.indexOf('\u4e00');
        char last = s.charAt(2);
        System.out.println(hash + " " + length + " " + found + " " + (int) last);
        System.out.println(s.equals(new String(new char[] {'\u0416', 'x', '\u4e00'})) + " " + s.substring(1, 2).length()
            + " " + (s + "y").length() + " " + s.compareTo("\u0416x"));
    }
}
