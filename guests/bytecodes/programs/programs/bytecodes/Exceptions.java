package programs.bytecodes;

/**
 * Throwing and catching (JVMS 6.5 athrow; 2.10 and 4.7.3 for the exception table, whose rows are tried in order; 3.12
 * and 3.13 for how javac writes catch and finally; 6.5 monitorexit and 2.11.10 for a synchronized method that ends by
 * a throw). Also what the machine throws by itself: for null, division, bounds, a cast, an array's size and store.
 */
public final class Exceptions {
    static class Problem extends Exception {
        final int code;

        Problem(String message, int code) {
            super(message);
            this.code = code;
        }
    }

    static class Smaller extends Problem {
        Smaller(String message) {
            super(message, -1);
        }
    }

    static class Unchecked extends RuntimeException {
        Unchecked(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static int id(int x) { return x; }

    static void fail(int how) throws Problem {
        if (how == 1) {
            throw new Problem("one", 1);
        }
        if (how == 2) {
            throw new Smaller("two");
        }
        if (how == 3) {
            throw new Unchecked("three", null);
        }
    }

    public static String thrownAndCaught() {
        try {
            fail(1);
            return "not thrown";
        } catch (Problem p) {
            return p.getMessage() + "," + p.code;
        }
    }

    static String which(int how) {
        try {
            fail(how);
            return "none";
        } catch (Smaller s) {
            return "smaller";
        } catch (Problem p) {
            return "problem";
        } catch (RuntimeException r) {
            return "runtime";
        }
    }

    public static String theFirstRowThatFits() {
        return which(0) + "," + which(1) + "," + which(2) + "," + which(3);
    }

    static String wider(int how) {
        try {
            fail(how);
            return "none";
        } catch (Exception e) {
            return e instanceof Smaller ? "a smaller" : e instanceof Problem ? "a problem" : "another";
        }
    }

    public static String caughtByAClassAbove() {
        return wider(1) + "," + wider(2) + "," + wider(3);
    }

    static int depth(int n) throws Problem {
        if (n == 0) {
            throw new Problem("bottom", 0);
        }
        return depth(n - 1) + 1;
    }

    public static String throughManyFrames() {
        try {
            return "" + depth(50);
        } catch (Problem p) {
            return p.getMessage();
        }
    }

    static String log;

    static int withFinally(int how) {
        try {
            log += "try ";
            fail(how);
            log += "after ";
            return 1;
        } catch (Smaller s) {
            log += "caught ";
            return 2;
        } catch (Problem p) {
            log += "rethrown ";
            throw new Unchecked("from a catch", p);
        } finally {
            log += "finally ";
        }
    }

    public static String finallyRunsEveryWay() {
        log = "";
        String out = "";
        for (int how = 0; how <= 3; how++) {
            try {
                out += withFinally(how);
            } catch (Unchecked u) {
                out += u.getMessage().equals("three") ? "T" : "U";
            }
            log += "| ";
        }
        return log + out;
    }

    @SuppressWarnings("finally")
    static int finallyWins() {
        try {
            throw new Unchecked("lost", null);
        } finally {
            return 7;
        }
    }

    static int returnedBeforeFinally() {
        int x = 1;
        try {
            return x;
        } finally {
            x = 2;
        }
    }

    public static String aReturnInFinallyAndAValueKeptOverIt() {
        return finallyWins() + "," + returnedBeforeFinally();
    }

    public static String nested() {
        String out = "";
        try {
            try {
                fail(1);
            } catch (Smaller s) {
                out += "inner ";
            } finally {
                out += "inner-finally ";
            }
        } catch (Problem p) {
            out += "outer ";
            try {
                fail(2);
            } catch (Problem q) {
                out += "again " + q.getMessage();
            }
        }
        return out;
    }

    public static String theCauseIsKept() {
        try {
            withFinally(1);
            return "none";
        } catch (Unchecked u) {
            Throwable cause = u.getCause();
            return u.getMessage() + " <- " + cause.getMessage() + "," + (cause instanceof Problem) + "," + (cause.getCause() == null);
        }
    }

    public static String thrownAgain() {
        Problem first = new Problem("first", 1);
        try {
            try {
                throw first;
            } catch (Problem p) {
                throw p;
            }
        } catch (Problem p) {
            return (p == first) + "," + p.getMessage();
        }
    }

    static void throwNull() throws Problem {
        Problem none = null;
        throw none;
    }

    public static String throwingNull() {
        try {
            throwNull();
            return "nothing";
        } catch (NullPointerException e) {
            return "NullPointerException";
        } catch (Problem p) {
            return "a problem";
        }
    }

    static class Box {
        int value;
        Box next;

        int get() {
            return value;
        }
    }

    static String machineThrows(int what) {
        Box none = null;
        int[] noArray = null;
        Object cat = "text";
        Object[] boxes = new Box[1];
        try {
            switch (what) {
                case 0: return "" + none.value;
                case 1: none.value = 1; return "stored";
                case 2: return "" + none.get();
                case 3: return "" + noArray[0];
                case 4: noArray[0] = 1; return "stored";
                case 5: return "" + noArray.length;
                case 6: return "" + id(1) / id(0);
                case 7: return "" + 1L % (long) id(0);
                case 8: return "" + new int[] {1, 2}[id(2)];
                case 9: return "" + ((Box) cat).value;
                case 10: return "" + new long[id(-1)].length;
                case 11: boxes[0] = cat; return "stored";
                case 12: synchronized (none) { return "locked"; }
                case 13: return "" + none.next.next;
                default: return "nothing";
            }
        } catch (NullPointerException e) {
            return "NPE";
        } catch (ArithmeticException e) {
            return "Arithmetic";
        } catch (ArrayIndexOutOfBoundsException e) {
            return "Bounds";
        } catch (ClassCastException e) {
            return "Cast";
        } catch (NegativeArraySizeException e) {
            return "Size";
        } catch (ArrayStoreException e) {
            return "Store";
        }
    }

    public static String whatTheMachineThrowsItself() {
        String out = "";
        for (int what = 0; what <= 14; what++) {
            out += machineThrows(what) + " ";
        }
        return out;
    }

    public static String theMachinesAreOfTheseClasses() {
        try {
            return "" + id(1) / id(0);
        } catch (Throwable t) {
            return (t instanceof ArithmeticException) + "," + (t instanceof RuntimeException) + "," + (t instanceof Exception) + "," + (t instanceof Error);
        }
    }

    static final Object LOCK = new Object();
    static int inside;

    static void throwsUnderALock(int how) throws Problem {
        synchronized (LOCK) {
            inside++;
            fail(how);
            inside += 10;
        }
    }

    public static String outOfASynchronizedBlock() {
        inside = 0;
        String out = "";
        try {
            throwsUnderALock(1);
        } catch (Problem p) {
            out += "thrown," + Thread.holdsLock(LOCK);
        }
        // The lock was given up on the way out: it is taken again here, twice over.
        synchronized (LOCK) {
            synchronized (LOCK) {
                out += "," + Thread.holdsLock(LOCK);
            }
        }
        return out + "," + Thread.holdsLock(LOCK) + "," + inside;
    }

    static class Guarded {
        int entered;

        synchronized void fails() throws Problem {
            entered++;
            throw new Problem("in a synchronized method", 5);
        }

        synchronized boolean held() {
            return Thread.holdsLock(this);
        }

        static synchronized void failsStatic() {
            throw new Unchecked("in a static synchronized method", null);
        }
    }

    public static String outOfASynchronizedMethod() {
        Guarded g = new Guarded();
        String out = "";
        try {
            g.fails();
        } catch (Problem p) {
            out += p.getMessage() + "," + Thread.holdsLock(g) + "," + g.held() + "," + g.entered;
        }
        try {
            Guarded.failsStatic();
        } catch (Unchecked u) {
            out += "," + Thread.holdsLock(Guarded.class);
        }
        return out;
    }

    static class Resource implements AutoCloseable {
        final String name;

        Resource(String name) {
            this.name = name;
            log += "open " + name + " ";
        }

        @Override
        public void close() throws Problem {
            log += "close " + name + " ";
            if (name.equals("b")) {
                throw new Problem("closing b", 0);
            }
        }
    }

    public static String tryWithResources() {
        log = "";
        try (Resource a = new Resource("a"); Resource b = new Resource("b")) {
            log += "body ";
            throw new Problem("body", 0);
        } catch (Problem p) {
            return log + p.getMessage() + " suppressed " + p.getSuppressed().length + " " + p.getSuppressed()[0].getMessage();
        }
    }

    public static String anExceptionsText() {
        return new Problem("a message", 1).toString() + ";" + new Unchecked(null, null).getMessage();
    }

    static int stackDepth(int n) {
        return n == 0 ? new Throwable().getStackTrace().length : stackDepth(n - 1);
    }

    public static String theStackTraceIsAsDeepAsTheCalls() {
        return "" + (stackDepth(5) - stackDepth(0));
    }

    private Exceptions() {}
}
