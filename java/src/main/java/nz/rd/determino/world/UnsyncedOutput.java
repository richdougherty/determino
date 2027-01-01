package nz.rd.determino.world;

/**
 * Output of a thread that had changed a file before, when a power failure would still have undone that change: an entry of
 * {@link World#unsyncedOutputs}.
 *
 * @param path the file
 * @param change how the thread changed it last: {@code write}, {@code create}, {@code rename} and so on
 * @param write where that was
 * @param destination {@code console}, or the addresses of a socket, such as {@code 10.0.0.1:5000 -> 10.0.0.2:80}
 * @param output the first output at this place after that write
 * @param times how often there was output at this place after a write at that place
 */
public record UnsyncedOutput(String path, String change, Race.Access write, String destination, Race.Access output, long times) {
    @Override
    public String toString() {
        return output.threadName() + " writes to " + destination + " at " + output.location() + (times > 1 ? " (" + times + " times)" : "")
                + ", step " + output.step() + ", while its " + change + " of " + path + " at " + write.location() + ", step "
                + write.step() + ", is not durable";
    }
}
