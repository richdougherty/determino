/** What `Changed` was compiled against. */
class Things {
    static int gone = 1;
    int goneToo = 1;
    static int retyped = 1;
    int retypedToo = 1;
    static int nowOfObjects = 1;
    int nowStatic = 1;
    static int hidden = 1;
    static int nowFinal = 1;
    int nowFinalToo = 1;

    Things() {}
    Things(int n, String[] of) {}
    static void lost(int n, String s, long[][] many) {}
    int lostToo() { return 1; }
    static int answersOther() { return 1; }
    static void nowOnAnObject() {}
    void nowOnNone() {}
    static void nowHidden() {}
    String calledFrom() { return "a method"; }
}

class Above { int same = 1; void isAbove() {} String moved() { return "from Above"; } }
class Below extends Above {
    @Override String moved() { return "from Below"; }
    void inBelow() {}
}

class NowAnInterface { static void of() {} void on() {} }
interface NowAClass { static void of() {} void on(); }
class NowAbstract { }
abstract class Shape { String name() { return "a shape"; } }
class Round extends Shape { }
interface Speaks { String says(); default String twice() { return says() + says(); } }
class Dog implements Speaks { public String says() { return "woof"; } }
class Stone implements Speaks { public String says() { return "..."; } }
class Shy implements Speaks { public String says() { return "s"; } }
interface Left { default String side() { return "left"; } }
interface Right { }
class Both implements Left, Right { }
enum Colour { RED, GREEN, BLUE }
class NowFinalClass { }
class OfFinal extends NowFinalClass { }
class Supers { }
class OfSupers extends Supers { }
interface Inter { }
class OfInter implements Inter { }
class HasFinal { int fixed(String s) { return 1; } }
class OfHasFinal extends HasFinal { @Override int fixed(String s) { return 2; } }

interface Plain { String a(); String b(); }
interface Rich { String a(); String b(); default void more() {} }
class HasB { public String b() { return "its b"; } }
class HidesB { public String b() { return "b that will hide"; } }
class Whole implements Plain, Rich { public String a() { return "a"; } public String b() { return "b"; } }
class OfPlain extends HasB implements Plain { public String a() { return "a"; } }
class OfRich extends HasB implements Rich { public String a() { return "a"; } }
class HidesPlain extends HidesB implements Plain { public String a() { return "a"; } }
class HidesRich extends HidesB implements Rich { public String a() { return "a"; } }
class Square extends Shape { @Override String name() { return "a square"; } }
class Echoes extends Shape { @Override String name() { return "not only " + super.name(); } }
class AboveMakes { AboveMakes(int n) {} }
class Makes extends AboveMakes { Makes() { super(1); } Makes(int n) { super(n); } }
class OfBoth extends Both { }
class NowSealed { }
class OfSealed extends NowSealed { }
interface NowSealedToo { }
class OfSealedToo implements NowSealedToo { }
interface Turns { void turned(); static void turnedToo() {} default void hidden() {} }
class Turned implements Turns { public void turned() {} }
class NowPrivate { NowPrivate() {} void on() {} }
