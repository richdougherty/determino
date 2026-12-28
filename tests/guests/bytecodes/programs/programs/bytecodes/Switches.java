package programs.bytecodes;

/**
 * tableswitch and lookupswitch (JVMS 6.5; both are padded so that their numbers begin at a multiple of four from
 * the method's start). javac takes a table where the cases are close together, filling gaps with the default, and
 * pairs to look through where they are far apart.
 */
public final class Switches {
    static String dense(int x) {
        switch (x) {
            case 0: return "nought";
            case 1: return "one";
            case 2: return "two";
            case 3: return "three";
            default: return "other";
        }
    }

    public static String aTable() {
        return dense(0) + "," + dense(1) + "," + dense(2) + "," + dense(3) + "," + dense(4) + "," + dense(-1) + "," + dense(Integer.MIN_VALUE) + "," + dense(Integer.MAX_VALUE);
    }

    static String gaps(int x) {
        switch (x) {
            case 10: return "ten";
            case 12: return "twelve";
            case 13: return "thirteen";
            case 16: return "sixteen";
            default: return "gap";
        }
    }

    public static String aTableWithGaps() {
        return gaps(9) + "," + gaps(10) + "," + gaps(11) + "," + gaps(12) + "," + gaps(13) + "," + gaps(14) + "," + gaps(15) + "," + gaps(16) + "," + gaps(17);
    }

    static String negative(int x) {
        switch (x) {
            case -2: return "a";
            case -1: return "b";
            case 0: return "c";
            case 1: return "d";
            default: return "-";
        }
    }

    public static String aTableFromBelowNought() {
        return negative(-3) + negative(-2) + negative(-1) + negative(0) + negative(1) + negative(2);
    }

    static String sparse(int x) {
        switch (x) {
            case -1000000: return "far below";
            case -1: return "minus one";
            case 7: return "seven";
            case 1000: return "a thousand";
            case Integer.MAX_VALUE: return "largest";
            case Integer.MIN_VALUE: return "smallest";
            default: return "none";
        }
    }

    public static String pairsLookedThrough() {
        return sparse(-1000000) + "," + sparse(-1) + "," + sparse(7) + "," + sparse(1000) + "," + sparse(Integer.MAX_VALUE) + "," + sparse(Integer.MIN_VALUE) + "," + sparse(0)
                + "," + sparse(8) + "," + sparse(999);
    }

    static String onePair(int x) {
        switch (x) {
            case 5: return "five";
            default: return "not five";
        }
    }

    static String onlyDefault(int x) {
        String out = "before";
        switch (x) {
            default: out = "default " + x;
        }
        return out;
    }

    public static String oneCaseAndNoneButDefault() {
        return onePair(5) + "," + onePair(6) + "," + onlyDefault(3);
    }

    static String through(int x) {
        String out = "";
        switch (x) {
            case 1: out += "1";
            case 2: out += "2";
            case 3: out += "3";
                break;
            case 4: out += "4";
            default: out += "d";
            case 5: out += "5";
        }
        return out;
    }

    public static String fallsThrough() {
        return through(1) + "," + through(2) + "," + through(3) + "," + through(4) + "," + through(5) + "," + through(6);
    }

    static int noDefault(int x) {
        int out = -1;
        switch (x) {
            case 1: out = 10; break;
            case 100: out = 20; break;
        }
        return out;
    }

    public static String withoutADefault() {
        return noDefault(1) + "," + noDefault(100) + "," + noDefault(50);
    }

    static String onChar(char c) {
        switch (c) {
            case 'a': return "A";
            case 'b': return "B";
            case '\uffff': return "last";
            default: return "?";
        }
    }

    static String onByte(byte b) {
        switch (b) {
            case -128: return "low";
            case 127: return "high";
            default: return "mid";
        }
    }

    public static String onSmallerKinds() {
        return onChar('a') + onChar('b') + onChar('\uffff') + onChar('c') + onByte((byte) -128) + onByte((byte) 127) + onByte((byte) 0);
    }

    enum Colour { RED, GREEN, BLUE }

    static String onEnum(Colour c) {
        switch (c) {
            case RED: return "r";
            case BLUE: return "b";
            default: return "other";
        }
    }

    public static String onAnEnum() {
        return onEnum(Colour.RED) + onEnum(Colour.GREEN) + onEnum(Colour.BLUE);
    }

    static int arrow(int x) {
        return switch (x) {
            case 1, 2, 3 -> x * 10;
            case 50 -> {
                int y = x + 1;
                yield y * 2;
            }
            default -> -x;
        };
    }

    public static String asAnExpression() {
        return arrow(1) + "," + arrow(3) + "," + arrow(50) + "," + arrow(7);
    }

    static String onString(String s) {
        switch (s) {
            case "one": return "1";
            case "two": return "2";
            // "Aa" and "BB" have one hash: javac tells them apart with equals.
            case "Aa": return "Aa!";
            case "BB": return "BB!";
            default: return "?";
        }
    }

    public static String onAString() {
        return onString("one") + onString("two") + onString("Aa") + onString("BB") + onString("three");
    }

    private Switches() {}
}
