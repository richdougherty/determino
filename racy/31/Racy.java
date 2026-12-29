import java.lang.invoke.VarHandle;

/** Written by scripts/raceless_programs.py 60 31 Racy racy: two threads each, with data races. */
public class Racy {
    abstract static class Whole extends Shapes.Shape {
        final int[] more = new int[8];

        int v() { return v; }

        void w(int i) { w = i; }

        int y() { return y; }

        void y(int i) { y = i; }

        synchronized int lockedY() { return y; }

        synchronized void lockedY(int i) { y = i; }

        @Override
        String end() {
            String all = r + "," + s + " " + x + y + v + w + this.all[0] + this.all[1] + " ";
            for (int i : more) { all += i; }
            return all + (box == null ? "" : " " + box.in) + (kept == null ? "" : " " + kept.in);
        }
    }

    static final class P0 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 1; box = new Shapes.Box(2); return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { l1 = (int) X.getVolatile(this); } v = 2; synchronized (this) { l2 = all[0]; y = 3; } v = 3; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P0().run(new P0()); }
    }

    static final class P1 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; w = l0; if (l1 == 0) { l0 = v; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 1) { for (int i = 0; i < 2; i++) { l0 = (int) X.getAndAdd(this, 1); } } l2 = v; synchronized (this) { l2 = y(); } all[0] = l1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P1().run(new P1()); }
    }

    static final class P2 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l2 = v; if (l1 == 1) { for (int i = 0; i < 2; i++) { l1 = w; } v = 3; } synchronized (this) { y(1); l2 = x; all[0] = 2; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = x + 1; l2 = all[1]; l2 = w; } w = l1 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P2().run(new P2()); }
    }

    static final class P3 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = 1; for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } synchronized (this) { l2 = w; { Shapes.Box t = box; if (t != null) { t.in = l2 + 1; } } } synchronized (this) { x = l2 + 1; l1 = w; box = new Shapes.Box(3); } w = l1 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { v = 1; } else { l1 = v; } l0 = w; l1 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P3().run(new P3()); }
    }

    static final class P4 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; X.set(this, l2); synchronized (this) { l0 = w; l1 = all[1]; { Shapes.Box t = box; if (t != null) { l2 = t.in; } } y(l1 + 1); } l1 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = 3; for (int i = 0; i < 2; i++) { y = all[0] + 1; l2 = w; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P4().run(new P4()); }
    }

    static final class P5 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { l2 = v; } synchronized (this) { kept = new Shapes.Kept(l1 + 1); l2 = v; } synchronized (this) { l2 = x; l0 = x; all[0] = 2; } synchronized (this) { for (int j = 0; j < 4; j++) { l0 += more[j]; } l0 = w; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { l0 = w; if (l0 == 0) { for (int j = 0; j < 4; j++) { more[j] = j; } w = 3; } else { l1 = w; } } w = 2; v = l2 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P5().run(new P5()); }
    }

    static final class P6 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l2 = y(); synchronized (this) { { Shapes.Box t = box; if (t != null) { l0 = t.in; } } w = l2; l1 = x; } l2 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l2 + 1; l2 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P6().run(new P6()); }
    }

    static final class P7 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 1) { l0 = X.compareAndSet(this, 1, 1) ? 1 : 0; } l0 = w; if (l2 == 1) { for (int i = 0; i < 3; i++) { l2 = w; } } v = 2; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = 1; y = l2; for (int i = 0; i < 3; i++) { l1 = (int) X.getAcquire(this); v = 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P7().run(new P7()); }
    }

    static final class P8 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { l0 = t.in; } } all[0] = l0 + 1; l0 = w; y = l2 + 1; } synchronized (this) { y = l1 + 1; } if (l1 == 0) { if (l2 == 1) { l0 = w; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = 3; w = l2 + 1; all[0] = 3; } l1 = (int) X.getAndAdd(this, 1); if (l0 == 0) { if (l1 == 0) { l0 = (int) X.getVolatile(this); w = l0 + 1; } l2 = y(); } else { if (l2 == 0) { l1 = X.compareAndSet(this, 0, 3) ? 1 : 0; } } for (int i = 0; i < 3; i++) { v = i + 1; X.setVolatile(this, i + 1); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P8().run(new P8()); }
    }

    static final class P9 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; w = l1 + 1; if (l1 == 0) { l1 = w; } w = 2; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; { Shapes.Kept t = kept; if (t != null) { l2 = t.in; } } l2 = (int) X.getAndAdd(this, 1); l1 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P9().run(new P9()); }
    }

    static final class P10 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; all[0] = 2; v = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l0 = v; w = 1; w = 2; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P10().run(new P10()); }
    }

    static final class P11 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l2 = w; synchronized (this) { all[0] = y + 1; l2 = y; all[0] = l0; } synchronized (this) { l1 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { if (l1 == 0) { w = 1; l1 = w; } else { v = l1; } } else { v = 3; } l0 = w; synchronized (this) { { Shapes.Box t = box; if (t != null) { l1 = t.in; } } l0 = y(); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P11().run(new P11()); }
    }

    static final class P12 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = l2; l0 = all[1]; l1 = all[0]; } l1 = (int) X.getAndAdd(this, 1); v = 3; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; l1 = v; l2 = w; if (l1 == 1) { X.set(this, l2); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P12().run(new P12()); }
    }

    static final class P13 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l0 = (int) X.getVolatile(this); l1 = y; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { if (i == 1) { l1 = (int) X.getOpaque(this); } else { l2 = w; } } for (int i = 0; i < 2; i++) { synchronized (this) { l0 = all[0]; } } synchronized (this) { { Shapes.Kept t = kept; if (t != null) { l0 = t.in; } } for (int j = 0; j < 4; j++) { more[j] = j + 1; } l0 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P13().run(new P13()); }
    }

    static final class P14 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { for (int j = 0; j < 4; j++) { more[j] = l2; } kept = new Shapes.Kept(3); l1 = (int) X.getAndAdd(this, 1); } for (int i = 0; i < 3; i++) { synchronized (this) { l2 = all[0]; l1 = all[0]; } synchronized (this) { w = i + 1; l2 = all[1]; } } l1 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { w = l0 + 1; y = y + 1; l2 = y; } v = l1; synchronized (this) { all[1] = l2; l0 = y; } synchronized (this) { all[0] = y + 1; w = 3; l1 = all[0]; all[1] = 3; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P14().run(new P14()); }
    }

    static final class P15 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l0 = all[0]; all[1] = all[0] + 1; } v = l0 + 1; l2 = v; X.setOpaque(this, l2); return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 0) { l2 = (int) X.getAndAdd(this, 1); synchronized (this) { l2 = all[0]; } } else { X.setVolatile(this, 3); } l2 = all[1]; synchronized (this) { l1 = all[0]; l2 = y; for (int j = 0; j < 8; j++) { more[j] = 1; } } l1 = (int) X.getVolatile(this); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P15().run(new P15()); }
    }

    static final class P16 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l1 = all[1]; box = new Shapes.Box(l1); l2 = all[1]; } synchronized (this) { y = y + 1; y = 1; for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = l0; l0 = all[0]; } l1 = (int) X.getAndAdd(this, 1); l1 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P16().run(new P16()); }
    }

    static final class P17 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l1 = all[0]; y = 1; } for (int i = 0; i < 2; i++) { l0 = w; synchronized (this) { l1 = y; } } w = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l1 = v; if (l2 == 1) { synchronized (this) { l0 = all[0]; l2 = all[0]; all[0] = l2; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P17().run(new P17()); }
    }

    static final class P18 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; x = l1 + 1; l2 = X.compareAndSet(this, 0, 3) ? 1 : 0; for (int i = 0; i < 2; i++) { l1 = v; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { synchronized (this) { l1 = v; all[0] = l0; all[0] = 2; } } l0 = w; l0 = w; w = l0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P18().run(new P18()); }
    }

    static final class P19 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = l2 + 1; l2 = x; synchronized (this) { l0 = all[1]; { Shapes.Box t = box; if (t != null) { l1 = t.in; } } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l2 = x; { Shapes.Box t = box; if (t != null) { t.in = 2; } } l0 = all[1]; } synchronized (this) { { Shapes.Kept t = kept; if (t != null) { l2 = t.in; } } { Shapes.Box t = box; if (t != null) { t.in = l2; } } } w = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P19().run(new P19()); }
    }

    static final class P20 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = 3; l2 = y; l2 = y(); } synchronized (this) { l2 = all[0]; w = l2; { Shapes.Kept t = kept; if (t != null) { l0 = t.in; } } } synchronized (this) { all[1] = 2; { Shapes.Box t = box; if (t != null) { t.in = 1; } } } w = l1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = 1; for (int j = 0; j < 4; j++) { more[j] = j + 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P20().run(new P20()); }
    }

    static final class P21 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = l2; all[1] = all[1] + 1; l1 = y; } for (int j = 0; j < 8; j++) { more[j] = 3; } l2 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = l0 + 1; } } X.setRelease(this, 3); } v = l2 + 1; for (int i = 0; i < 3; i++) { l1 = v; synchronized (this) { y = all[1] + 1; all[1] = l2 + 1; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P21().run(new P21()); }
    }

    static final class P22 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l1 = all[1]; } w = l1 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 0) { l2 = w; } else { for (int i = 0; i < 2; i++) { v = 2; } } x = 2; l0 = w; for (int i = 0; i < 3; i++) { w = 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P22().run(new P22()); }
    }

    static final class P23 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[0] = l1; l1 = (int) X.get(this); } l2 = X.compareAndSet(this, 1, 3) ? 1 : 0; v = 2; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 1) { synchronized (this) { l1 = all[1]; } w = 1; } else { X.setVolatile(this, l0); } v = 2; synchronized (this) { l1 = y(); l0 = all[0]; } w = 2; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P23().run(new P23()); }
    }

    static final class P24 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; w = 2; v = l0 + 1; if (l1 == 1) { w = 3; } else { synchronized (this) { l0 = x; l1 = w; } } synchronized (this) { for (int j = 0; j < 8; j++) { l1 += more[j]; } y = l1; v = 2; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l1 + 1; if (l0 == 0) { synchronized (this) { l2 = x; l1 = y; for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } } w = 3; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P24().run(new P24()); }
    }

    static final class P25 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l0 = X.weakCompareAndSetPlain(this, 1, 3) ? 1 : 0; synchronized (this) { all[0] = 1; all[1] = 1; y(l0); } synchronized (this) { l2 = all[1]; l0 = y; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l0 = v; l2 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P25().run(new P25()); }
    }

    static final class P26 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l0 = y; } synchronized (this) { l1 = v; l1 = all[1]; for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } w = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l0 = y(); all[0] = l2 + 1; w = 2; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P26().run(new P26()); }
    }

    static final class P27 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; X.setVolatile(this, 3); v = l0; v = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; synchronized (this) { l0 = y; for (int j = 0; j < 8; j++) { more[j] = 1; } all[0] = 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P27().run(new P27()); }
    }

    static final class P28 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l0 = all[1]; l2 = x; } l1 = v; w = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; l1 = v; for (int i = 0; i < 3; i++) { if (l1 == 1) { l0 = w; v = l1; } else { l2 = v; } } l1 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P28().run(new P28()); }
    }

    static final class P29 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = l0; } synchronized (this) { kept = new Shapes.Kept(l0 + 1); { Shapes.Kept t = kept; if (t != null) { l0 = t.in; } } for (int j = 0; j < 4; j++) { more[j] = l0 + 1; } } if (l2 == 0) { v = l0; synchronized (this) { l0 = all[1]; } } synchronized (this) { all[1] = all[0] + 1; l0 = y; { Shapes.Box t = box; if (t != null) { l1 = t.in; } } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; l1 = y; l0 = w; synchronized (this) { all[0] = l1 + 1; box = new Shapes.Box(l2); l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P29().run(new P29()); }
    }

    static final class P30 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { X.setVolatile(this, l1); all[1] = all[1] + 1; l0 = y; all[0] = l0; } v = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l1 = (int) X.getAndSet(this, 2); l0 = (int) X.get(this); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P30().run(new P30()); }
    }

    static final class P31 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = l2 + 1; all[0] = l2 + 1; l2 = all[0]; } for (int i = 0; i < 3; i++) { synchronized (this) { l2 = y; l0 = y; l1 = y; } } l1 = v; synchronized (this) { l1 = all[1]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = 3; } l1 = w; synchronized (this) { all[0] = 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P31().run(new P31()); }
    }

    static final class P32 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { l1 = (int) X.getAndSet(this, 1); } l0 = x; w = l0; synchronized (this) { l0 = y(); l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[0] = 2; all[0] = 2; y = 1; } synchronized (this) { all[1] = 1; } w = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P32().run(new P32()); }
    }

    static final class P33 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l1 = (int) X.getAndAdd(this, 1); x = l0; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { kept = new Shapes.Kept(l2); all[0] = y + 1; } l1 = v; synchronized (this) { y = l1 + 1; all[1] = l2; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P33().run(new P33()); }
    }

    static final class P34 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { l1 = v; X.set(this, i); } synchronized (this) { l0 = all[1]; l0 = all[1]; { Shapes.Box t = box; if (t != null) { t.in = l0 + 1; } } } l2 = w; synchronized (this) { l1 = y; l2 = y; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 2; i++) { v = l1; X.set(this, 1); } for (int i = 0; i < 2; i++) { synchronized (this) { l0 = all[1]; all[0] = l2 + 1; } if (l0 == 1) { l0 = X.compareAndSet(this, 0, 1) ? 1 : 0; } } synchronized (this) { y = l0; l0 = (int) X.getVolatile(this); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P34().run(new P34()); }
    }

    static final class P35 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[0] = 1; v = l2; } synchronized (this) { all[0] = 3; all[1] = all[0] + 1; l2 = all[0]; all[1] = 2; } synchronized (this) { all[0] = l1 + 1; all[1] = all[0] + 1; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { synchronized (this) { w = l1; l1 = y; for (int j = 0; j < 4; j++) { more[j] = l2 + 1; } all[1] = l1; } } else { l1 = (int) X.getAndAdd(this, 1); } if (l1 == 0) { l2 = v; } l0 = X.compareAndSet(this, 0, 2) ? 1 : 0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P35().run(new P35()); }
    }

    static final class P36 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; X.setVolatile(this, 1); l0 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l2 = w; synchronized (this) { y = l2; all[0] = all[0] + 1; } synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = 3; } } y = l0 + 1; } for (int i = 0; i < 2; i++) { l1 = v; synchronized (this) { all[1] = 1; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P36().run(new P36()); }
    }

    static final class P37 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 1) { l1 = w; } l0 = w; v = 2; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y(l1); } w = 3; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P37().run(new P37()); }
    }

    static final class P38 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 0) { for (int i = 0; i < 3; i++) { v = l0; w = l0; } } synchronized (this) { all[0] = l0 + 1; l0 = x; } synchronized (this) { y = l2; l2 = all[0]; l1 = y; w = l0; } synchronized (this) { l1 = y(); l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; X.setOpaque(this, 1); synchronized (this) { l0 = y; } for (int i = 0; i < 3; i++) { synchronized (this) { l0 = all[0]; y = l2; { Shapes.Box t = box; if (t != null) { l2 = t.in; } } } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P38().run(new P38()); }
    }

    static final class P39 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 1) { v = l2; w = l1; } else { synchronized (this) { y = y + 1; { Shapes.Kept t = kept; if (t != null) { l2 = t.in; } } l0 = all[1]; } } synchronized (this) { all[1] = 3; all[1] = 3; l1 = y(); l1 = y; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = l0; } l0 = X.weakCompareAndSetPlain(this, 1, 3) ? 1 : 0; l2 = v; l0 = X.compareAndSet(this, 1, 2) ? 1 : 0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P39().run(new P39()); }
    }

    static final class P40 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { kept = new Shapes.Kept(1); l1 = y; l0 = all[1]; } l2 = v; synchronized (this) { box = new Shapes.Box(3); all[1] = 2; l2 = x; l1 = y(); } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 1) { w = 1; } v = l0 + 1; l0 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P40().run(new P40()); }
    }

    static final class P41 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 0) { l0 = w; } synchronized (this) { y(l1); } for (int i = 0; i < 2; i++) { if (l2 == 0) { l0 = v; } } synchronized (this) { y = 1; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l0 = x; l0 = x; } synchronized (this) { x = l1 + 1; v = 2; x = l1; all[1] = l0; } synchronized (this) { l1 = y; x = l0; l2 = x; } synchronized (this) { y = l1; all[0] = l0; x = l2 + 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P41().run(new P41()); }
    }

    static final class P42 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { x = 3; all[0] = 2; } l1 = w; synchronized (this) { l1 = all[0]; l0 = x; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { kept = new Shapes.Kept(l1); x = 3; l2 = v; all[0] = 1; } synchronized (this) { l0 = x; l0 = all[1]; l1 = w; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P42().run(new P42()); }
    }

    static final class P43 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 0) { l1 = v; w = 1; } synchronized (this) { box = new Shapes.Box(l1); l1 = all[0]; l0 = v; } for (int i = 0; i < 3; i++) { l0 = w; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { box = new Shapes.Box(l2 + 1); } l0 = v; l2 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P43().run(new P43()); }
    }

    static final class P44 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { box = new Shapes.Box(l0 + 1); x = 2; } l1 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = 2; box = new Shapes.Box(l1 + 1); { Shapes.Kept t = kept; if (t != null) { l1 = t.in; } } v = l2; } l2 = v; for (int i = 0; i < 3; i++) { l1 = w; v = 2; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P44().run(new P44()); }
    }

    static final class P45 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l1 = w; l2 = w; v = 3; w = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l2; w = l1; w = l1 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P45().run(new P45()); }
    }

    static final class P46 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 0) { if (l2 == 1) { w = 2; } else { l0 = w; } } else { w = l0 + 1; } if (l0 == 1) { synchronized (this) { l0 = all[1]; { Shapes.Kept t = kept; if (t != null) { l0 = t.in; } } } } synchronized (this) { l0 = v; l1 = x; all[0] = x + 1; } v = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l1; v = l1 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P46().run(new P46()); }
    }

    static final class P47 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = 2; y = all[0] + 1; all[1] = l2 + 1; } synchronized (this) { l2 = y(); y = l0; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = l0; } l2 = X.compareAndSet(this, 0, 1) ? 1 : 0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P47().run(new P47()); }
    }

    static final class P48 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; w = l2 + 1; for (int i = 0; i < 3; i++) { synchronized (this) { all[0] = 1; l1 = x; all[0] = 1; } } v = l0; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l0 = x; synchronized (this) { l0 = v; l0 = all[1]; } if (l0 == 1) { all[0] = 2; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P48().run(new P48()); }
    }

    static final class P49 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; X.setVolatile(this, l0 + 1); synchronized (this) { l1 = all[0]; kept = new Shapes.Kept(l0); } for (int i = 0; i < 2; i++) { l1 = w; synchronized (this) { v = l0; l0 = y; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l2 = all[1]; l1 = all[1]; } v = l1 + 1; l0 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P49().run(new P49()); }
    }

    static final class P50 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = l2; w = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; x = 3; synchronized (this) { l0 = w; l1 = x; } synchronized (this) { x = 2; } w = l2 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P50().run(new P50()); }
    }

    static final class P51 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { x = l2; } w = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l2; synchronized (this) { for (int j = 0; j < 8; j++) { more[j] = 3; } y = y + 1; l2 = all[1]; } l0 = all[0]; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P51().run(new P51()); }
    }

    static final class P52 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { w = l0; l2 = w; } l2 = all[1]; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; all[1] = 2; if (l0 == 1) { synchronized (this) { l1 = y; all[0] = 1; all[1] = l2; } } else { l0 = w; } l2 = X.compareAndSet(this, 1, 1) ? 1 : 0; synchronized (this) { all[0] = 2; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P52().run(new P52()); }
    }

    static final class P53 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 1; l0 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int j = 0; j < 8; j++) { l0 += more[j]; } synchronized (this) { { Shapes.Box t = box; if (t != null) { l1 = t.in; } } v = l1; all[1] = l2; y = all[0] + 1; } synchronized (this) { box = new Shapes.Box(l0 + 1); box = new Shapes.Box(2); l2 = y(); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P53().run(new P53()); }
    }

    static final class P54 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 0) { l0 = y; for (int i = 0; i < 3; i++) { l0 = w; } } for (int i = 0; i < 3; i++) { synchronized (this) { l2 = x; box = new Shapes.Box(l0); l2 = y; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l0; l0 = all[0]; if (l2 == 0) { v = l2 + 1; l0 = w; } else { synchronized (this) { y = l2; l2 = x; } } synchronized (this) { all[0] = 3; w = l2; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P54().run(new P54()); }
    }

    static final class P55 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { if (l1 == 0) { all[0] = l2 + 1; } l1 = (int) X.getAndAdd(this, 1); } else { l0 = w; } w = 3; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = l2; all[1] = 3; } for (int i = 0; i < 3; i++) { X.setVolatile(this, 2); } l0 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P55().run(new P55()); }
    }

    static final class P56 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; w = 2; for (int i = 0; i < 2; i++) { synchronized (this) { X.setRelease(this, 1); l0 = all[1]; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { for (int i = 0; i < 3; i++) { l1 = w; v = l0 + 1; } l0 = v; } else { l2 = v; } l1 = x; l2 = X.compareAndSet(this, 1, 1) ? 1 : 0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P56().run(new P56()); }
    }

    static final class P57 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 3; l0 = v; v = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { synchronized (this) { y = 2; } x = l0 + 1; } l1 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P57().run(new P57()); }
    }

    static final class P58 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = 3; } } { Shapes.Box t = box; if (t != null) { l1 = t.in; } } all[0] = l1; w = 3; } all[1] = x + 1; synchronized (this) { x = l1; y = l1; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = 1; x = all[1] + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P58().run(new P58()); }
    }

    static final class P59 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = 2; for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } w = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l2 = w; v = l0 + 1; synchronized (this) { w = l0 + 1; all[0] = l1 + 1; } synchronized (this) { for (int j = 0; j < 4; j++) { l0 += more[j]; } x = l0; all[1] = 3; l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P59().run(new P59()); }
    }
}
