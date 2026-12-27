package nz.rd.determino.world;

import java.util.List;

/** A process of a machine. See {@link Machine#java} for more than the first. */
public sealed class EmulatedProcess extends Runs permits PlayedProcess {
    EmulatedProcess(World world, String of) {
        super(world, of);
    }

    static EmulatedProcess of(World world, String of) {
        return world.truth("is played", of) ? new PlayedProcess(world, of) : new EmulatedProcess(world, of);
    }

    public Machine machine() {
        return new Machine(world, Integer.parseInt(of.substring(0, of.indexOf('/'))));
    }

    /** Counted from 0 on its machine. To programs it is one more: {@link ProcessHandle#pid()}. */
    public int number() {
        return Integer.parseInt(of.substring(of.indexOf('/') + 1));
    }

    /** Those that aren't gone. */
    public List<EmulatedThread> threads() {
        return own();
    }

    /** What it wrote to the console, where others may write, too. */
    public String output() {
        return world.ask("output", of).get(0);
    }

    /**
     * It ends at once, and its program has no say in it: {@code kill -9}. What it had open is closed, its locks are let go, and
     * what it stored in mapped files stays.
     */
    public void kill() {
        world.step("kill " + of);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EmulatedProcess p && p.world == world && p.of.equals(of);
    }

    @Override
    public int hashCode() {
        return of.hashCode();
    }

    @Override
    public String toString() {
        return "process " + of;
    }
}
