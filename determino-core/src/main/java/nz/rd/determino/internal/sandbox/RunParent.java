package nz.rd.determino.internal.sandbox;

/**
 * The parent of a class loader the program made whose own parents don't reach the run (the platform's, none): the one the
 * program gave, but for the names only rewritten code uses, the hooks' and the copies', which are the run's. So the
 * classes of every loader made in a run are of that run ({@link Program#runsLoader}). The program doesn't meet it: {@code
 * getParent()} gives what it stands for ({@link ClassesRt#parentGiven}).
 */
final class RunParent extends ClassLoader {
    static {
        registerAsParallelCapable();
    }

    final Program.Loader run;

    RunParent(ClassLoader given, Program.Loader run) {
        super(given);
        this.run = run;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        return name.startsWith(Program.SURROGATE_BINARY) || name.startsWith("nz.rd.determino.internal.")
                ? run.loadClass(name)
                : super.loadClass(name, resolve);
    }
}
