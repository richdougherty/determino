package nz.rd.determino.world;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a real client and a real server sent each other, for a {@link Server} that repeats the server's side:
 *
 * <pre>{@code
 * Recording session = Recording.read(Path.of("session.json"), Recording::lines);
 * Server server = world.server(7000).replay(session);
 * }</pre>
 *
 * <p>The program {@code java -cp determino.jar nz.rd.determino.world.Recording 3399 3306 session.json} makes one: a proxy on
 * port 3399 between a real client and a real server on port 3306. Files made by {@code python3 -m determino.record} are the same.
 */
public final class Recording {
    /** The client sends so many messages, and then the server these. */
    record Exchanged(int requests, byte[] asked, List<byte[]> replies) {}

    private static final Pattern CHUNK = Pattern.compile("\\[\\s*\"([cs])\"\\s*,\\s*\"([0-9a-fA-F]*)\"\\s*\\]");

    final List<Exchanged> exchanges;
    final Function<byte[], List<byte[]>> messages;

    private Recording(List<Exchanged> exchanges, Function<byte[], List<byte[]>> messages) {
        this.exchanges = exchanges;
        this.messages = messages;
    }

    /** The first connection of a recording in a file. {@link #read(Path, Function, int)}. */
    public static Recording read(Path file, Function<byte[], List<byte[]>> messages) {
        return read(file, messages, 0);
    }

    /**
     * Reads a recording from a file.
     *
     * @param messages reexchanges the whole messages at the start of the bytes that it is given: {@link #lines}, {@link #mysqlPackets}, or
     *     a method for another protocol
     * @param connection the number of the recorded connection to play, counted from 0
     */
    public static Recording read(Path file, Function<byte[], List<byte[]>> messages, int connection) {
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // A list of connections, each a list of chunks, which hold no brackets.
        List<List<Matcher>> all = new ArrayList<>();
        int depth = 0;
        for (int at = 0; at < text.length(); at++) {
            char c = text.charAt(at);
            if (c == '[' && ++depth == 2) {
                all.add(new ArrayList<>());
            } else if (c == '[' && depth == 3) {
                Matcher chunk = CHUNK.matcher(text).region(at, text.length());
                if (!chunk.lookingAt()) {
                    throw new IllegalArgumentException("not a recording: " + file);
                }
                all.get(all.size() - 1).add(chunk);
            } else if (c == ']') {
                depth--;
            }
        }
        if (connection < 0 || connection >= all.size()) {
            throw new IllegalArgumentException("no connection " + connection + ": the recording has " + all.size());
        }
        List<Exchanged> exchanges = new ArrayList<>();
        ByteArrayOutputStream asked = new ByteArrayOutputStream(), said = new ByteArrayOutputStream();
        for (Matcher chunk : all.get(connection)) {
            boolean isClient = chunk.group(1).equals("c");
            if (isClient && said.size() > 0) {
                exchanges.add(exchanged(messages, asked, said));
            }
            (isClient ? asked : said).writeBytes(HexFormat.of().parseHex(chunk.group(2)));
        }
        if (said.size() > 0) {
            exchanges.add(exchanged(messages, asked, said));
        }
        return new Recording(List.copyOf(exchanges), messages);
    }

    private static Exchanged exchanged(Function<byte[], List<byte[]>> messages, ByteArrayOutputStream asked, ByteArrayOutputStream said) {
        byte[] request = asked.toByteArray();
        asked.reset();
        List<byte[]> replies = List.copyOf(messages.apply(said.toByteArray()));
        said.reset();
        return new Exchanged(messages.apply(request).size(), request, replies);
    }

    /** The complete lines at the start, each with its line end. */
    public static List<byte[]> lines(byte[] data) {
        List<byte[]> found = new ArrayList<>();
        for (int at = 0, from = 0; at < data.length; at++) {
            if (data[at] == '\n') {
                found.add(Arrays.copyOfRange(data, from, at + 1));
                from = at + 1;
            }
        }
        return found;
    }

    /** The complete MySQL or MariaDB packets at the start: 3 bytes of length, 1 of sequence, and the payload. */
    public static List<byte[]> mysqlPackets(byte[] data) {
        List<byte[]> found = new ArrayList<>();
        for (int from = 0; from + 4 <= data.length; ) {
            int end = from + 4 + ((data[from] & 255) | (data[from + 1] & 255) << 8 | (data[from + 2] & 255) << 16);
            if (end > data.length) {
                break;
            }
            found.add(Arrays.copyOfRange(data, from, end));
            from = end;
        }
        return found;
    }

    /**
     * The number of the first exchange in which the recorded client sent this text, for {@link Server#replay(Recording, int)}. An
     * exchange is what the client sends until the server replies, with that reply.
     *
     * @throws IllegalArgumentException if the client never sent it
     */
    public int exchangeContaining(String text) {
        for (int i = 0; i < exchanges.size(); i++) {
            // One character for each byte, on both sides.
            String asked = new String(exchanges.get(i).asked(), StandardCharsets.ISO_8859_1);
            if (asked.contains(new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1))) {
                return i;
            }
        }
        throw new IllegalArgumentException("the recorded client never sent \"" + text + '"');
    }

    /** How many exchanges the recorded connection has. */
    public int exchanges() {
        return exchanges.size();
    }

    @Override
    public String toString() {
        return "recording of " + exchanges.size() + " exchanges";
    }

    /**
     * Records: passes each connection made to port {@code listen} of this computer on to port {@code target}, one connection after
     * another, and writes the file after each. Runs until the program is stopped.
     */
    public static void record(int listen, int target, Path file) throws IOException {
        InetAddress here = InetAddress.getLoopbackAddress();
        List<String> connections = new ArrayList<>();
        try (ServerSocket listener = new ServerSocket(listen, 50, here)) {
            while (true) {
                List<String> chunks = new ArrayList<>();
                try (Socket client = listener.accept(); Socket server = new Socket(here, target)) {
                    Thread replies = new Thread(() -> pass("s", server, client, chunks), "replies");
                    replies.setDaemon(true);
                    replies.start();
                    pass("c", client, server, chunks);
                    replies.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                connections.add("[" + String.join(", ", chunks) + "]");
                // Under its name there is always a whole recording: the one before, or this one.
                Path beside = file.resolveSibling(file.getFileName() + ".part");
                Files.writeString(beside, "[" + String.join(", ", connections) + "]");
                Files.move(beside, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Until one side has closed: then neither goes on. */
    private static void pass(String way, Socket from, Socket to, List<String> chunks) {
        byte[] data = new byte[1 << 16];
        try {
            for (int count; (count = from.getInputStream().read(data)) >= 0; ) {
                synchronized (chunks) {
                    chunks.add("[\"" + way + "\", \"" + HexFormat.of().formatHex(data, 0, count) + "\"]");
                }
                to.getOutputStream().write(data, 0, count);
            }
        } catch (IOException closed) {
            // The other direction has ended.
        }
        for (Socket s : List.of(from, to)) {
            try {
                s.shutdownOutput();
                s.shutdownInput();
            } catch (IOException closed) {
                // Already.
            }
        }
    }

    /** {@link #record} with the arguments LISTEN_PORT SERVER_PORT FILE. */
    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            System.err.println("usage: java -cp determino.jar " + Recording.class.getName() + " LISTEN_PORT SERVER_PORT FILE");
            System.exit(2);
        }
        record(Integer.parseInt(args[0]), Integer.parseInt(args[1]), Path.of(args[2]));
    }
}
