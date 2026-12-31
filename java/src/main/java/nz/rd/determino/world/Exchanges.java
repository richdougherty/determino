package nz.rd.determino.world;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Every sequence of some messages to a server, from one moment, as a tree: the result of {@link Client#eachExchange}. */
public final class Exchanges {
    private final Client client;
    private final Function<Optional<Exchange>, Map<String, byte[]>> messages;
    private final long maxSteps;
    private final List<Exchange> all = new ArrayList<>();

    private Exchanges(Client client, Function<Optional<Exchange>, Map<String, byte[]>> messages, long maxSteps) {
        this.client = client;
        this.messages = messages;
        this.maxSteps = maxSteps;
    }

    static Exchanges of(
            Client client, Function<Optional<Exchange>, Map<String, byte[]>> messages, int depth, int most, long maxSteps) {
        Exchanges tree = new Exchanges(client, messages, maxSteps);
        tree.follow(client, Optional.empty(), depth, most);
        return tree;
    }

    private void follow(Client here, Optional<Exchange> last, int depth, int most) {
        for (Map.Entry<String, byte[]> message : messages.apply(last).entrySet()) {
            if (all.size() == most) {
                throw new IllegalArgumentException(
                        "more than " + most + " exchanges: pass fewer messages, less depth, or a greater `most`");
            }
            try (World world = here.world().copy()) {
                Client copy = here.on(world);
                byte[] reply = new byte[0];
                Optional<String> unreached = Optional.empty();
                try {
                    reply = copy.request(message.getValue(), Duration.ZERO, maxSteps);
                } catch (NotReachedException e) {
                    unreached = Optional.of(e.getMessage());
                }
                List<String> before = last.map(Exchange::path).orElse(List.of());
                List<String> path = Stream.concat(before.stream(), Stream.of(message.getKey())).toList();
                Exchange came = new Exchange(path, reply, copy.ended(), unreached);
                all.add(came);
                if (path.size() < depth && came.ended().isEmpty() && unreached.isEmpty()) {
                    follow(copy, Optional.of(came), depth, most);
                }
            }
        }
    }

    /** An exchange for each message sent. What followed it comes right after it. */
    public List<Exchange> all() {
        return List.copyOf(all);
    }

    /** The exchange at the end of this path of names. */
    public Exchange get(String... path) {
        return all.stream().filter(e -> e.path().equals(List.of(path))).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no exchange " + String.join(", ", path)));
    }

    /**
     * The exchanges in which one message got more replies than one: the server read a part of the message as messages of their own,
     * such as the data of a command that it refused, or the rest of a request's body. Whoever writes those data then gives the server
     * commands.
     *
     * @param reply occurs once in each reply, such as {@code HTTP/1.1 [2-5]}; {@code ^} matches at each line
     * @param expected by a message's name, how many replies are right, for messages that hold several
     */
    public List<Exchange> extraReplies(String reply, Map<String, Integer> expected) {
        Pattern one = Pattern.compile(reply, Pattern.MULTILINE);
        return all.stream()
                .filter(e -> one.matcher(e.text()).results().count() > expected.getOrDefault(e.path().get(e.path().size() - 1), 1))
                .toList();
    }

    /**
     * The connection after these messages, in a copy of the world, to go on from there. They are sent again: the tree keeps no
     * worlds, which would take megabytes each. Close its {@link Client#world} when it is done with.
     */
    public Client clientAfter(String... path) {
        Client copy = client.on(client.world().copy());
        for (int n = 0; n < path.length; n++) {
            Optional<Exchange> last = n == 0 ? Optional.empty() : Optional.of(get(List.of(path).subList(0, n).toArray(String[]::new)));
            byte[] message = messages.apply(last).get(path[n]);
            if (message == null) {
                copy.world().close();
                throw new NoSuchElementException("no message " + path[n]);
            }
            copy.request(message, Duration.ZERO, maxSteps);
        }
        return copy;
    }

    /** Each message with its reply, indented under the one before it. */
    @Override
    public String toString() {
        return all.stream().map(Exchange::toString).collect(Collectors.joining("\n"));
    }
}
