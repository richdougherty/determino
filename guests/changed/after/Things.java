/** What `Changed` finds when it runs. */
class Things {
    static String retyped = "";
    String retypedToo = "";
    int nowOfObjects = 1;
    static int nowStatic = 1;
    private static int hidden = 1;
    static final int nowFinal = "1".length();
    final int nowFinalToo = "1".length();

    Things() {}
    static long answersOther() { return 1; }
    void nowOnAnObject() {}
    static void nowOnNone() {}
    private static void nowHidden() {}
    String calledFrom() { return "a method"; }
}

class Above { int same = 1; void isAbove() {} String moved() { return "from Above"; } }
class Below extends Above {
    String same = "another";
}

interface NowAnInterface { static void of() {} void on(); }
class NowAClass { static void of() {} void on() {} }
abstract class NowAbstract { }
abstract class Shape { abstract String name(); }
interface Speaks { String says(); String another(); default String twice() { return another(); } }
class Stone { public String says() { return "..."; } }
class Shy { String says() { return "s"; } }
interface Left { default String side() { return "left"; } }
interface Right { default String side() { return "right"; } }
enum Colour { RED, BLUE, BLACK }
final class NowFinalClass { }
interface Supers { }
class Inter { }
class HasFinal { final int fixed(String s) { return 1; } }

class HasB { }
class HidesB { String b() { return "hidden"; } }
class Makes extends AboveMakes { Makes() { super(1); } }
class AboveMakes { AboveMakes(int n) {} }
sealed class NowSealed permits Allowed { }
final class Allowed extends NowSealed implements NowSealedToo { }
sealed interface NowSealedToo permits Allowed { }
interface Turns { static void turned() {} default void turnedToo() {} private void hidden() {} }
class NowPrivate { private NowPrivate() {} static NowPrivate one() { return null; } private void on() {} }
