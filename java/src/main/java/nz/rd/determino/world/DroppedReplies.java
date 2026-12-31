package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A run with every reply of a {@link Server} delivered, and one for each reply with only that one dropped: the result of
 * {@link Server#eachDroppedReply}.
 *
 * @param baseline the outcome with every reply delivered
 * @param replies the replies of that run, in order
 * @param runs the runs with a dropped reply, each on a copy of the world
 */
public record DroppedReplies<O>(O baseline, List<Reply> replies, List<Run<O>> runs) {
    /**
     * A reply of a server that the test plays: the data of one {@link Server.Connection#send(byte[])}.
     *
     * @param number its place among the replies of the run, from 1
     * @param connection the number of the connection
     * @param request what the program sent last on this connection before the reply
     * @param data the reply itself
     */
    public record Reply(int number, int connection, byte[] request, byte[] data) {
        /** The request as UTF-8. */
        public String requestText() {
            return new String(request, StandardCharsets.UTF_8);
        }

        private boolean isSame(Reply other) {
            return number == other.number && connection == other.connection && Arrays.equals(request, other.request)
                    && Arrays.equals(data, other.data);
        }

        @Override
        public String toString() {
            return "reply " + number + ", " + Server.shown(data) + " to " + Server.shown(request) + " on connection " + connection;
        }
    }

    /**
     * A run in which one reply was dropped.
     *
     * @param outcome what the test's function returned; null if it threw
     * @param error what it threw, such as an {@link AssertionError}; null if it returned
     */
    public record Run<O>(Reply reply, O outcome, Throwable error) {
        @Override
        public String toString() {
            return "without " + reply + ": " + (error != null ? error : FaultSweep.shown(outcome));
        }
    }

    /** The replies that a server sends in one run, and the number of the one that is dropped; 0 for none. */
    static final class Watch {
        private final List<Reply> replies = new ArrayList<>();
        private final int dropped;
        final boolean closes;

        Watch(int dropped, boolean closes) {
            this.dropped = dropped;
            this.closes = closes;
        }

        /** For the server of a copy of the world, which goes on counting for itself. */
        Watch copy() {
            Watch copy = new Watch(dropped, closes);
            copy.replies.addAll(replies);
            return copy;
        }

        /** Notes a reply that is about to be sent. Whether it is the one to drop. */
        boolean drops(int connection, byte[] request, byte[] data) {
            replies.add(new Reply(replies.size() + 1, connection, request, data));
            return replies.size() == dropped;
        }

        List<Reply> replies() {
            return List.copyOf(replies);
        }

        /** Whether up to this reply the run was the same as the one with these. */
        boolean isSameUpTo(int number, List<Reply> others) {
            if (replies.size() < number) {
                return false;
            }
            for (int i = 0; i < number; i++) {
                if (!replies.get(i).isSame(others.get(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    /** Those of the runs whose outcome differs from the baseline, or that threw. */
    public List<Run<O>> different() {
        return runs.stream().filter(r -> r.error() != null || !Objects.deepEquals(r.outcome(), baseline)).toList();
    }

    /** The number of runs and the baseline, and then a line for each run that differs. */
    @Override
    public String toString() {
        List<Run<O>> different = different();
        String head = "dropped " + runs.size() + " of " + replies.size() + " replies, one per run; " + different.size()
                + (different.size() == 1 ? " differs" : " differ") + " from the baseline " + FaultSweep.shown(baseline);
        return Stream.concat(Stream.of(head), different.stream().map(Run::toString)).collect(Collectors.joining("\n"));
    }
}
