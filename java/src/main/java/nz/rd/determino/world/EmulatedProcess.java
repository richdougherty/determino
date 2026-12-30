package nz.rd.determino.world;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A process on a machine. See {@link Machine#java} for additional processes. */
public sealed class EmulatedProcess extends AbstractProcess permits ScriptedProcess {
    EmulatedProcess(World world, String id) {
        super(world, id);
    }

    static EmulatedProcess of(World world, String id) {
        return world.truth("is scripted", id) ? new ScriptedProcess(world, id) : new EmulatedProcess(world, id);
    }

    public Machine machine() {
        return new Machine(world, Integer.parseInt(id.substring(0, id.indexOf('/'))));
    }

    /**
     * The process number on its machine, counted from 0. Programs see one more than this value:
     * {@link ProcessHandle#pid()}.
     */
    public int number() {
        return Integer.parseInt(id.substring(id.indexOf('/') + 1));
    }

    /** The threads that have not ended. */
    public List<EmulatedThread> threads() {
        return ownThreads();
    }

    /** The text it wrote to the console, which others may also write to. */
    public String output() {
        return world.ask("output", id).get(0);
    }

    /**
     * Ends the process immediately without letting its program intervene, like {@code kill -9}. Anything it had open is
     * closed, its locks are released, and data stored in mapped files remains.
     */
    public void kill() {
        world.step("kill " + id);
    }

    /**
     * Requests the process to end, like {@code kill} with no options or Ctrl-C at the console. A JVM runs its shutdown
     * hooks in their own threads alongside the other threads. Not on Windows.
     */
    public void terminate() {
        world.step("signal " + id + "/15");
    }

    /** The program used to start the process, followed by its arguments. */
    public List<String> command() {
        return world.ask("command", id);
    }

    /** The working directory of the process. */
    public String directory() {
        return world.ask("directory", id).get(0);
    }

    /** The environment variables that the process was started with. */
    public Map<String, String> environment() {
        Map<String, String> all = new LinkedHashMap<>();
        for (String e : world.ask("environment", id)) {
            int at = e.indexOf('=', 1);
            all.put(at < 0 ? e : e.substring(0, at), at < 0 ? "" : e.substring(at + 1));
        }
        return all;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EmulatedProcess p && p.world == world && p.id.equals(id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "process " + id;
    }
}
