package nz.rd.determino.world;

import java.util.List;
import java.util.Optional;

/**
 * A system call of a program: one that changes a file ({@link World#eachFailedSyscall}, {@link Machine#eachPowerCut}), or a read or
 * write that a system could cut short ({@link World#eachShortIo}).
 *
 * @param number its place among such calls of the run, from 1
 * @param thread the thread that makes it
 * @param call {@code read}, {@code write}, {@code sync}, {@code resize}, {@code create}, {@code empty} (a file that is opened to be
 *     written anew), {@code rename}, {@code remove}, {@code link}, {@code make link}, {@code clone} or {@code make directory}
 * @param path the file; {@code (deleted)} for one without a name any more; the address at the other end of a connection;
 *     {@code (pipe)} or {@code (console)}
 * @param to the other path of a {@code rename}, a link or a {@code clone}
 * @param size how many bytes a {@code read} or {@code write} transfers, or how long a {@code resize} makes the file
 * @param location where the thread stands in the innermost method that is not the JDK's, such as {@code shop.Store.save:15}
 * @param errors the errors that this call commonly returns, and {@code disk_full} if it needs room on the disk
 */
public record Syscall(
        int number,
        EmulatedThread thread,
        String call,
        String path,
        Optional<String> to,
        long size,
        Optional<String> location,
        List<String> errors) {
    /** So many words has one. */
    static final int WORDS = 7;

    static Syscall of(World world, int number, List<String> words) {
        Optional<String> to = Optional.of(words.get(3)).filter(t -> !t.isEmpty());
        Optional<String> location = Optional.of(words.get(5)).filter(t -> !t.isEmpty());
        List<String> errors = words.get(6).isEmpty() ? List.of() : List.of(words.get(6).split(" "));
        return new Syscall(number, new EmulatedThread(world, words.get(0)), words.get(1), words.get(2), to, Long.parseLong(words.get(4)),
                location, errors);
    }

    /** What the same call of another copy of the world has in common with it. */
    List<Object> same() {
        return List.of(thread.id(), call, path, to, size, location);
    }

    /** One line, such as {@code call 2, write of 6000 bytes, /tmp/report at Report.main:11}. */
    @Override
    public String toString() {
        String bytes = call.equals("read") || call.equals("write") || call.equals("resize") ? " of " + size + " bytes," : "";
        return "call " + number + ", " + call + bytes + " " + path + to.map(t -> " to " + t).orElse("")
                + location.map(l -> " at " + l).orElse("");
    }
}
