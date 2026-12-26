import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;

/** Compiled against one version of some classes, and run with another (JLS 13). Every place is run twice. */
public class Changed {
    interface Try { Object now() throws Throwable; }

    static void tries(String what, Try it) {
        for (int i = 0; i < 2; i++) {
            try {
                System.out.println(what + ": " + it.now());
            } catch (Throwable t) {
                System.out.println(what + ": " + t);
                for (Throwable c = t; c != null; c = c.getCause()) {
                    if (c != t) System.out.println("  because of " + c);
                    StackTraceElement[] from = c.getStackTrace();
                    for (int k = 0; k < Math.min(2, from.length); k++) System.out.println("    " + from[k]);
                }
            }
        }
    }

    /** An instruction may say something else once it has worked, so many come to the same one. */
    static String speaks(Speaks s) { return s.says(); }
    static String twice(Speaks s) { return s.twice(); }
    static String names(Shape s) { return s.name(); }
    static String b(Plain p) { return p.b(); }
    static String b(Rich r) { return r.b(); }
    static String side(Left l) { return l.side(); }

    static String colour(Colour c) {
        switch (c) {
            case RED: return "red";
            case GREEN: return "green";
            case BLUE: return "blue";
            default: return "none of these";
        }
    }

    public static void main(String[] args) throws Exception {
        Things t = new Things();
        tries("a static field that is gone", () -> Things.gone);
        tries("a put to it", () -> Things.gone = 2);
        tries("a field that is gone", () -> t.goneToo);
        tries("a put to it", () -> t.goneToo = 2);
        tries("a static field of another type", () -> Things.retyped);
        tries("a field of another type", () -> t.retypedToo);
        tries("a field that isn't static now", () -> Things.nowOfObjects);
        tries("a put to it", () -> Things.nowOfObjects = 2);
        tries("a field that is static now", () -> t.nowStatic);
        tries("a put to it", () -> t.nowStatic = 2);
        tries("a private field", () -> Things.hidden);
        tries("a put to a static final field", () -> Things.nowFinal = 2);
        tries("a put to a final field", () -> t.nowFinalToo = 2);
        tries("a field above one of the same name", () -> new Below().same);
        tries("a field of null that is gone", () -> ((Things) null).goneToo);

        tries("a constructor that is gone", () -> new Things(1, null));
        tries("a static method that is gone", () -> { Things.lost(1, "", null); return 1; });
        tries("a method that is gone", () -> t.lostToo());
        tries("a method of null that is gone", () -> ((Things) null).lostToo());
        tries("a method that answers something else", () -> Things.answersOther());
        tries("a method that isn't static now", () -> { Things.nowOnAnObject(); return 1; });
        tries("a method that is static now", () -> { t.nowOnNone(); return 1; });
        tries("a private method", () -> { Things.nowHidden(); return 1; });
        tries("a method that is only above now", () -> new Below().moved());
        tries("a method below that is gone", () -> { new Below().inBelow(); return 1; });

        tries("a static method of what is an interface now", () -> { NowAnInterface.of(); return 1; });
        tries("a method of what is an interface now", () -> { ((NowAnInterface) null).on(); return 1; });
        tries("an object of what is an interface now", () -> new NowAnInterface());
        tries("a static method of what is a class now", () -> { NowAClass.of(); return 1; });
        tries("a method of what is a class now", () -> { ((NowAClass) null).on(); return 1; });
        tries("an object of what is abstract now", () -> new NowAbstract());

        tries("a method that is abstract now", () -> names(new Round()));
        tries("another that has it", () -> names(new Square()));
        tries("the first, later", () -> names(new Round()));
        tries("the same of null", () -> names(null));
        tries("one that isn't of the interface now, at first", () -> speaks(new Stone()));
        tries("an interface's method", () -> speaks(new Dog()));
        tries("one that isn't of the interface now, later", () -> speaks(new Stone()));
        tries("the same of null", () -> speaks(null));
        tries("a new method of an interface", () -> twice(new Dog()));
        for (Plain p : new Plain[] { new OfPlain(), new HidesPlain(), new Whole(), new OfPlain(), new HidesPlain() }) {
            tries("a plain interface's method, of " + p.getClass(), () -> b(p));
        }
        for (Rich r : new Rich[] { new OfRich(), new HidesRich(), new Whole(), new OfRich(), new HidesRich() }) {
            tries("one of an interface with a default, of " + r.getClass(), () -> b(r));
        }
        tries("the method that a class lacks", () -> new OfPlain().b());
        tries("the same with a default beside it", () -> new OfRich().b());
        tries("a hidden method", () -> new HidesPlain().b());
        tries("a reference to it", () -> { Supplier<String> r = ((Plain) new OfPlain())::b; return r.get(); });
        tries("a reference to one of an interface with a default", () -> { Supplier<String> r = ((Rich) new OfRich())::b; return r.get(); });
        MethodHandles.Lookup l = MethodHandles.lookup();
        MethodType text = MethodType.methodType(String.class);
        MethodHandle name = l.findVirtual(Shape.class, "name", text);
        tries("a handle to an abstract method", () -> (String) name.invokeExact((Shape) new Round()));
        MethodHandle b = l.findVirtual(Plain.class, "b", text);
        tries("a handle to an interface's method", () -> (String) b.invokeExact((Plain) new Whole()));
        tries("the same of a class without it", () -> (String) b.invokeExact((Plain) new OfPlain()));
        tries("the same of one that hides it", () -> (String) b.invokeExact((Plain) new HidesPlain()));
        MethodHandle rich = l.findVirtual(Rich.class, "b", text);
        tries("the same with a default beside it", () -> (String) rich.invokeExact((Rich) new OfRich()));
        tries("a handle to a method that is gone", () -> l.findVirtual(Things.class, "lostToo", MethodType.methodType(int.class)));
        tries("a handle to a field that is gone", () -> l.findGetter(Things.class, "goneToo", int.class));
        tries("a handle to one that isn't static now", () -> l.findStatic(Things.class, "nowOnAnObject", MethodType.methodType(void.class)));
        tries("a handle to one that is static now", () -> l.findVirtual(Turns.class, "turned", MethodType.methodType(void.class)));
        tries("a method by reflection", () -> Plain.class.getMethod("b").invoke(new OfPlain()));
        tries("a method that asks above for what is abstract now", () -> new Echoes().name());
        tries("a constructor that is only above now", () -> new Makes(1));
        tries("an interface's method that is static now", () -> { ((Turns) new Turned()).turned(); return 1; });
        tries("an interface's method that isn't static now", () -> { Turns.turnedToo(); return 1; });
        tries("an interface's method that is private now", () -> { ((Turns) new Turned()).hidden(); return 1; });
        tries("a private constructor", () -> new NowPrivate());
        tries("two defaults, of a class below", () -> new OfBoth().side());
        tries("two defaults", () -> side(new Both()));
        tries("two defaults, of the class", () -> new Both().side());
        for (Colour c : Colour.values()) tries("a switch over " + c, () -> colour(c));

        tries("a reference to a static method that is gone", () -> { Try r = Things::answersOther; return r.now(); });
        tries("a reference to a method that is gone", () -> { Try r = t::lostToo; return r.now(); });
        tries("a reference to a constructor that is gone", () -> { Supplier<Object> r = NowAbstract::new; return r.get(); });
        tries("a reference to a static method of what is an interface now", () -> { Runnable r = NowAnInterface::of; r.run(); return 1; });
        tries("a reference to a static method of what is a class now", () -> { Runnable r = NowAClass::of; r.run(); return 1; });
        tries("a reference to a method that is there", () -> { Try r = t::calledFrom; return r.now(); });

        tries("a class above that is final now", () -> new OfFinal());
        tries("a class above that is an interface now", () -> new OfSupers());
        tries("an interface that is a class now", () -> new OfInter());
        tries("a class above that is sealed now", () -> new OfSealed());
        tries("an interface that is sealed now", () -> new OfSealedToo());
        tries("a final method that is overridden", () -> new OfHasFinal());
    }
}
