package nz.rd.determino.world;

import java.util.List;

/** A process on a machine. See {@link Machine#java} for additional processes. */
public sealed class EmulatedProcess extends Runs permits ScriptedProcess {
    EmulatedProcess(World world, String of) {
        super(world, of);
    }

    static EmulatedProcess of(World world, String of) {
        return world.truth("is scripted", of) ? new ScriptedProcess(world, of) : new EmulatedProcess(world, of);
    }

    public Machine machine() {
        return new Machine(world, Integer.parseInt(of.substring(0, of.indexOf('/'))));
    }

    /**
     * The process number on its machine, counted from 0. Programs see one more than this value:
     * {@link ProcessHandle#pid()}.
     */
    public int number() {
        return Integer.parseInt(of.substring(of.indexOf('/') + 1));
    }

    /** The threads that have not ended. */
    public List<EmulatedThread> threads() {
        return own();
    }

    /** The text it wrote to the console, which others may also write to. */
    public String output() {
        return world.ask("output", of).get(0);
    }

    /**
     * Ends the process immediately without letting its program intervene, like {@code kill -9}. Anything it had open is
     * closed, its locks are released, and data stored in mapped files remains.
     */
    public void kill() {
        world.step("kill " + of);
    }

    /**
     * Requests the process to end, like {@code kill} with no options or Ctrl-C at the console. A JVM runs its shutdown
     * hooks in their own threads alongside the other threads. Not on Windows.
     */
    public void terminate() {
        world.step("signal " + of + "/15");
    }

    /** The program used to start the process, followed by its arguments. */
    public List<String> command() {
        return world.ask("command", of);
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
