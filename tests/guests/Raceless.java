import java.lang.invoke.VarHandle;

/** Written by scripts/raceless_programs.py 40 1: two threads each, and no data race. */
public class Raceless {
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
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[0] = 2; y = l0; } synchronized (this) { X.setVolatile(this, l1); all[1] = y + 1; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l2 = v; w = l2 + 1; l1 = (int) X.getVolatile(this); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P0().run(new P0()); }
    }

    static final class P1 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l2 = (int) X.getAndSet(this, 3); VarHandle.loadLoadFence(); for (int i = 0; i < 3; i++) { l1 = v; } synchronized (this) { all[1] = y + 1; l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l1 = w; l1 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P1().run(new P1()); }
    }

    static final class P2 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { VarHandle.fullFence(); l2 = all[1]; } l0 = (int) X.getVolatile(this); for (int i = 0; i < 3; i++) { VarHandle.storeStoreFence(); } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l0 = (int) X.getAndSet(this, 3); all[0] = 1; } synchronized (this) { y(l1); kept = new Shapes.Kept(2); for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } for (int i = 0; i < 3; i++) { l2 = X.compareAndSet(this, 0, 1) ? 1 : 0; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P2().run(new P2()); }
    }

    static final class P3 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { VarHandle.fullFence(); } else { synchronized (this) { y = l1; y = 2; } } synchronized (this) { y = l1 + 1; y = 1; l1 = y(); l0 = v; } if (l1 == 1) { l0 = w; if (l2 == 1) { X.setVolatile(this, 3); w = 3; } } else { for (int i = 0; i < 2; i++) { v = 1; l0 = w; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l0; if (l0 == 0) { if (l1 == 0) { v = l1 + 1; } VarHandle.fullFence(); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P3().run(new P3()); }
    }

    static final class P4 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 2; v = 1; l2 = w; synchronized (this) { kept = new Shapes.Kept(2); l0 = x; l1 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l0; l0 = w; if (l2 == 0) { VarHandle.fullFence(); } else { w = 3; } l2 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P4().run(new P4()); }
    }

    static final class P5 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { synchronized (this) { y = i; l2 = x; l0 = y; } if (i == 0) { w = i + 1; } } if (l0 == 0) { w = l2 + 1; synchronized (this) { x = 2; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 2; i++) { w = i + 1; } l2 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P5().run(new P5()); }
    }

    static final class P6 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { for (int j = 0; j < 8; j++) { more[j] = l1 + 1; } l2 = w; } l2 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; VarHandle.storeStoreFence(); l1 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P6().run(new P6()); }
    }

    static final class P7 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 2; i++) { l2 = w; } synchronized (this) { l1 = all[0]; all[0] = all[1] + 1; l1 = all[0]; } l1 = w; synchronized (this) { y(l1); { Shapes.Box t = box; if (t != null) { l1 = t.in; } } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 2; i++) { synchronized (this) { x = l1 + 1; l1 = y; } synchronized (this) { box = new Shapes.Box(l1); l0 = v; l0 = y; } } v = l1; w = 2; if (l0 == 0) { if (l1 == 1) { l0 = v; l2 = w; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P7().run(new P7()); }
    }

    static final class P8 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l1 = w; l0 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { for (int j = 0; j < 4; j++) { l0 += more[j]; } y(3); l2 = y; } l2 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P8().run(new P8()); }
    }

    static final class P9 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { l0 = X.compareAndSet(this, 0, 3) ? 1 : 0; if (l0 == 1) { w = l1 + 1; } else { v = l0 + 1; } } else { if (l1 == 1) { l1 = (int) X.getAndSet(this, 3); l0 = (int) X.getAndSet(this, 2); } else { l0 = v; } } synchronized (this) { l1 = all[0]; all[0] = l1; l2 = y; } v = l2; synchronized (this) { l2 = all[0]; box = new Shapes.Box(l2 + 1); box = new Shapes.Box(l1); } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[0] = l0 + 1; } X.setVolatile(this, 1); synchronized (this) { kept = new Shapes.Kept(2); all[1] = 3; } for (int i = 0; i < 2; i++) { synchronized (this) { l1 = (int) X.getVolatile(this); l1 = all[0]; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P9().run(new P9()); }
    }

    static final class P10 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { x = x + 1; w = 2; } for (int i = 0; i < 2; i++) { l0 = w; synchronized (this) { all[0] = 1; } } v = l2; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l2 = y; l2 = y; l1 = y; w = l0 + 1; } l2 = v; for (int i = 0; i < 3; i++) { synchronized (this) { l0 = all[1]; l2 = x; all[1] = all[1] + 1; v = 2; } synchronized (this) { y(2); } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P10().run(new P10()); }
    }

    static final class P11 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l0 = w; l0 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l0 = v; v = l2; if (l2 == 1) { l0 = lockedY(); } else { l0 = v; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P11().run(new P11()); }
    }

    static final class P12 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 1; synchronized (this) { all[0] = 2; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = 3; l2 = (int) X.getAndAdd(this, 1); l2 = v; if (l1 == 0) { for (int i = 0; i < 3; i++) { v = 2; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P12().run(new P12()); }
    }

    static final class P13 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { l2 = X.compareAndSet(this, 0, 3) ? 1 : 0; for (int i = 0; i < 2; i++) { l2 = v; VarHandle.loadLoadFence(); } } else { X.setVolatile(this, 2); } X.setVolatile(this, l1); l0 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = 3; } } { Shapes.Box t = box; if (t != null) { t.in = 1; } } for (int j = 0; j < 8; j++) { more[j] = 3; } } if (l2 == 1) { l1 = (int) X.getVolatile(this); } w = l2 + 1; for (int i = 0; i < 2; i++) { if (l1 == 0) { l0 = v; } else { v = 3; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P13().run(new P13()); }
    }

    static final class P14 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 0) { w = l2; } lockedY(2); l0 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; w = 2; v = l0 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P14().run(new P14()); }
    }

    static final class P15 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; w = l0; l0 = w; v = 2; synchronized (this) { y = l0; y = 3; l2 = all[0]; l1 = v; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; synchronized (this) { y = l2 + 1; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P15().run(new P15()); }
    }

    static final class P16 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = l1; if (l1 == 0) { l2 = v; } X.setVolatile(this, l2); return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l0; synchronized (this) { all[1] = y + 1; { Shapes.Box t = box; if (t != null) { t.in = l0; } } } synchronized (this) { l1 = y; y = l2 + 1; for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } } l2 = X.compareAndSet(this, 0, 1) ? 1 : 0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P16().run(new P16()); }
    }

    static final class P17 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l0 = w; l1 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { l1 = w; } v = l0 + 1; w = l2; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P17().run(new P17()); }
    }

    static final class P18 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { w = 2; } else { if (l0 == 1) { l0 = v; l0 = w; } } w = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { for (int i = 0; i < 2; i++) { l1 = v; } l2 = w; } else { w = 2; } v = l0 + 1; v = 2; synchronized (this) { all[1] = y + 1; all[0] = l2; x = l0; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P18().run(new P18()); }
    }

    static final class P19 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l2 = w; synchronized (this) { x = x + 1; x = x + 1; l1 = x; } for (int i = 0; i < 3; i++) { l1 = w; synchronized (this) { l1 = x; w = l1 + 1; } } v = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = 2; synchronized (this) { y(l2); all[1] = l1 + 1; y = 1; } w = 3; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P19().run(new P19()); }
    }

    static final class P20 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l0 = X.compareAndSet(this, 0, 2) ? 1 : 0; w = l2 + 1; synchronized (this) { l0 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; X.setVolatile(this, 1); l0 = v; if (l0 == 0) { synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = 1; } } } if (l1 == 0) { v = 1; } else { X.setVolatile(this, l0 + 1); } } else { v = l2 + 1; } synchronized (this) { l1 = y; l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P20().run(new P20()); }
    }

    static final class P21 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { x = x + 1; } for (int i = 0; i < 2; i++) { l1 = w; synchronized (this) { all[1] = x + 1; y = 1; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } { Shapes.Box t = box; if (t != null) { t.in = l1; } } all[1] = 2; } v = 2; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P21().run(new P21()); }
    }

    static final class P22 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l0 = y; } for (int i = 0; i < 3; i++) { synchronized (this) { l2 = y; } l1 = (int) X.getVolatile(this); } synchronized (this) { X.setVolatile(this, l0); l2 = y(); } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 1) { if (l1 == 1) { w = l1 + 1; } if (l0 == 1) { w = 3; } else { l2 = w; } } else { if (l0 == 0) { l1 = v; l2 = v; } } if (l0 == 1) { w(2); l1 = w; } synchronized (this) { kept = new Shapes.Kept(3); l0 = y(); } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P22().run(new P22()); }
    }

    static final class P23 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y = 3; } VarHandle.storeStoreFence(); return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { l2 = t.in; } } } w = 1; v = l2 + 1; for (int i = 0; i < 3; i++) { synchronized (this) { l1 = y; x = 2; l0 = x; } if (l0 == 0) { v = l1 + 1; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P23().run(new P23()); }
    }

    static final class P24 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l1 = (int) X.getAndAdd(this, 1); for (int i = 0; i < 3; i++) { l1 = w; } l2 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l1 = (int) X.getAndSet(this, 3); l1 = (int) X.getAndSet(this, 3); v = l1 + 1; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P24().run(new P24()); }
    }

    static final class P25 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = l0 + 1; l0 = (int) X.getVolatile(this); for (int i = 0; i < 2; i++) { v = 3; } synchronized (this) { l0 = all[1]; y = 2; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; w = l0; for (int i = 0; i < 3; i++) { synchronized (this) { l1 = (int) X.getAndAdd(this, 1); all[0] = 2; y = l0 + 1; all[1] = l1 + 1; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P25().run(new P25()); }
    }

    static final class P26 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 1; synchronized (this) { all[0] = 1; { Shapes.Box t = box; if (t != null) { t.in = l0; } } } synchronized (this) { all[1] = 1; } for (int i = 0; i < 3; i++) { synchronized (this) { kept = new Shapes.Kept(i); } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 1) { X.setVolatile(this, 2); } synchronized (this) { all[1] = l1; l0 = (int) X.getAndAdd(this, 1); } l2 = w; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P26().run(new P26()); }
    }

    static final class P27 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l1 == 0) { synchronized (this) { for (int j = 0; j < 8; j++) { more[j] = 3; } } } synchronized (this) { l1 = all[0]; w = l2 + 1; l2 = y(); l0 = all[1]; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l1 = w; all[0] = l1 + 1; } synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = l0 + 1; } } l0 = v; } l0 = (int) X.getAndAdd(this, 1); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P27().run(new P27()); }
    }

    static final class P28 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { y(l2); } l0 = w; v = 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { l2 = w; l2 = y(); l1 = y; } w = l0; l0 = v; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P28().run(new P28()); }
    }

    static final class P29 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = 1; if (l1 == 1) { l2 = v; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l0 = v; VarHandle.storeStoreFence(); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P29().run(new P29()); }
    }

    static final class P30 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l2 = w; synchronized (this) { for (int j = 0; j < 4; j++) { more[j + 4] = more[j] + 1; } y = 2; all[0] = l2 + 1; } if (l1 == 0) { w = l2; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = 1; } } x = l0; for (int j = 0; j < 4; j++) { more[j] = 3; } } synchronized (this) { y = 3; all[1] = x + 1; l0 = x; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P30().run(new P30()); }
    }

    static final class P31 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; v = l1; for (int i = 0; i < 2; i++) { synchronized (this) { l2 = x; l1 = y(); } synchronized (this) { kept = new Shapes.Kept(l1 + 1); } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { x = l2 + 1; all[0] = l1 + 1; } v = 3; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P31().run(new P31()); }
    }

    static final class P32 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l0 == 1) { l2 = w; v = l2; } synchronized (this) { l0 = x; l1 = x; kept = new Shapes.Kept(1); } l0 = w; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { v = 1; l1 = y(); } for (int i = 0; i < 3; i++) { synchronized (this) { for (int j = 0; j < 4; j++) { l0 += more[j]; } l1 = x; l2 = all[0]; } } w = l2 + 1; synchronized (this) { x = l2; for (int j = 0; j < 4; j++) { l2 += more[j]; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P32().run(new P32()); }
    }

    static final class P33 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = 3; l1 = all[0]; y = 3; } if (l2 == 0) { l2 = (int) X.getAndSet(this, 2); v = l1; } else { VarHandle.fullFence(); } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 2; i++) { l0 = w; } if (l2 == 1) { for (int i = 0; i < 3; i++) { l1 = w; l0 = (int) X.getAndAdd(this, 1); } } l2 = v(); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P33().run(new P33()); }
    }

    static final class P34 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; X.setVolatile(this, 1); synchronized (this) { y = y + 1; l1 = y; y = l1 + 1; } l2 = (int) X.getVolatile(this); synchronized (this) { all[0] = all[1] + 1; for (int j = 0; j < 8; j++) { more[j] = 2; } } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; l2 = (int) X.getAndAdd(this, 1); for (int i = 0; i < 2; i++) { if (i == 0) { VarHandle.fullFence(); l2 = v; } else { l1 = (int) X.getAndAdd(this, 1); } synchronized (this) { l2 = y; all[1] = l0; all[0] = 2; } } synchronized (this) { l0 = w; y = y + 1; l1 = y; all[1] = all[0] + 1; } for (int i = 0; i < 2; i++) { synchronized (this) { l1 = y; l0 = y; } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P34().run(new P34()); }
    }

    static final class P35 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; l1 = v(); for (int i = 0; i < 3; i++) { l0 = v; v = 3; } l0 = v; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { all[1] = l2; l1 = all[0]; } l0 = X.compareAndSet(this, 0, 1) ? 1 : 0; synchronized (this) { { Shapes.Box t = box; if (t != null) { l2 = t.in; } } l0 = all[1]; l1 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P35().run(new P35()); }
    }

    static final class P36 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; if (l2 == 0) { synchronized (this) { for (int j = 0; j < 4; j++) { more[j] = 3; } all[1] = l2 + 1; } synchronized (this) { w = 3; kept = new Shapes.Kept(3); } } else { synchronized (this) { l0 = y; } } l0 = w; w = l2 + 1; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = 2; w = l2 + 1; synchronized (this) { w(2); l2 = all[0]; } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P36().run(new P36()); }
    }

    static final class P37 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; VarHandle.fullFence(); w(l0 + 1); for (int i = 0; i < 2; i++) { l2 = w; synchronized (this) { l2 = y; y = l2; } } v = 2; return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l1; synchronized (this) { { Shapes.Kept t = kept; if (t != null) { l0 = t.in; } } } return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P37().run(new P37()); }
    }

    static final class P38 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; for (int i = 0; i < 3; i++) { if (l0 == 1) { w = 2; } } synchronized (this) { l1 = x; all[1] = l2; } synchronized (this) { { Shapes.Box t = box; if (t != null) { t.in = 3; } } l2 = x; } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; v = l0; if (l0 == 0) { if (l2 == 1) { w = l0; lockedY(l0); } else { l0 = v; } } w = l2 + 1; w = l0; return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P38().run(new P38()); }
    }

    static final class P39 extends Whole {
        int a() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { x = 3; y = 1; x = all[1] + 1; } v = l2 + 1; synchronized (this) { x = l2; l0 = x; box = new Shapes.Box(l0); } return l0 + 10 * l1 + 100 * l2; }
        int b() { int l0 = 0, l1 = 0, l2 = 0; synchronized (this) { kept = new Shapes.Kept(3); } v = l2 + 1; VarHandle.fullFence(); return l0 + 10 * l1 + 100 * l2; }
        public static void main(String[] args) throws Exception { new P39().run(new P39()); }
    }
}
