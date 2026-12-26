// flags: ; seconds: 900
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * What a call that blocks in a virtual thread does to its carrier. There is one carrier, and a virtual thread blocks in the call: can a second one run?
 * If at most one carrier is allowed, only when the first left it; if at most two, also when the call asked for a replacement.
 * Each question has a JVM of its own. The questions about a fifo need mkfifo.
 */
public class Carrier {
    interface Call {
        void go() throws Exception;
    }

    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final byte[] MUCH = new byte[1 << 20];
    private static final Map<String, Call> CALLS = new LinkedHashMap<>();
    private static final List<Object> KEPT = new ArrayList<>();

    static {
        CALLS.put("Thread.sleep", () -> Thread.sleep(60_000));
        CALLS.put("Object.wait", () -> {
            Object o = new Object();
            synchronized (o) {
                o.wait();
            }
        });
        CALLS.put("ServerSocket.accept", () -> new ServerSocket(0, 5, LOOPBACK).accept());
        CALLS.put("Socket, read", () -> connected().getInputStream().read());
        CALLS.put("Socket, write to one who doesn't read", () -> fill(connected().getOutputStream()));
        CALLS.put("SocketChannel, read", () -> {
            ServerSocketChannel l = keep(ServerSocketChannel.open().bind(new InetSocketAddress(LOOPBACK, 0)));
            SocketChannel.open(l.getLocalAddress()).read(ByteBuffer.allocate(1));
        });
        CALLS.put("ServerSocketChannel.accept, Unix domain", () -> keep(ServerSocketChannel.open(StandardProtocolFamily.UNIX)).bind(null).accept());
        CALLS.put("DatagramSocket.receive", () -> new DatagramSocket(0, LOOPBACK).receive(new DatagramPacket(new byte[1], 1)));
        CALLS.put("DatagramChannel.receive", () -> DatagramChannel.open().bind(new InetSocketAddress(LOOPBACK, 0)).receive(ByteBuffer.allocate(1)));
        CALLS.put("Pipe, read", () -> keep(Pipe.open()).source().read(ByteBuffer.allocate(1)));
        CALLS.put("Selector.select()", () -> Selector.open().select());
        CALLS.put("Selector.select(60000)", () -> Selector.open().select(60_000));
        CALLS.put("System.in, read", () -> System.in.read());
        CALLS.put("Process, read its output", () -> child().getInputStream().read());
        CALLS.put("Process, write its input", () -> fill(child().getOutputStream()));
        CALLS.put("Process.waitFor", () -> child().waitFor());
        CALLS.put("FileChannel.lock, held by another process", () -> {
            Path f = Files.createTempFile("lock", "");
            keep(java("hold", f.toString()).start()).getInputStream().read();
            FileChannel.open(f, StandardOpenOption.WRITE).lock();
        });
        CALLS.put("FileInputStream, open a fifo", () -> new FileInputStream(fifo()));
        CALLS.put("FileInputStream, read a fifo", () -> new FileInputStream(heldFifo()).read());
        CALLS.put("FileOutputStream, write to a fifo", () -> fill(new FileOutputStream(heldFifo())));
        CALLS.put("RandomAccessFile, read a fifo", () -> new RandomAccessFile(heldFifo(), "rw").read());
        CALLS.put("Files.newInputStream, open a fifo", () -> Files.newInputStream(Path.of(fifo())));
        CALLS.put("Files.newInputStream, read a fifo", () -> Files.newInputStream(Path.of(heldFifo())).read());
        CALLS.put("FileChannel, read a fifo", () -> FileChannel.open(Path.of(heldFifo()), StandardOpenOption.READ).read(ByteBuffer.allocate(1)));
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            for (String call : CALLS.keySet()) {
                String one = answer(1, call);
                String two = answer(2, call);
                System.out.println(call + ": " + switch (one + ", " + two) {
                    case "runs, runs" -> "leaves the carrier";
                    case "waits, runs" -> "keeps the carrier and asks for a replacement";
                    case "waits, waits" -> "keeps the carrier";
                    default -> one + "; " + two;
                });
            }
        } else if (args[0].equals("hold")) {
            try (FileChannel c = FileChannel.open(Path.of(args[1]), StandardOpenOption.WRITE); FileLock l = c.lock()) {
                System.out.println("held");
                Thread.sleep(20_000);
            }
        } else if (args[0].equals("sleep")) {
            Thread.sleep(20_000);
        } else {
            System.out.println(ask(args[1]));
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    private static String answer(int carriers, String call) throws Exception {
        Process p = java("ask", call, "-Djdk.virtualThreadScheduler.parallelism=1", "-Djdk.virtualThreadScheduler.maxPoolSize=" + carriers).start();
        String s = new BufferedReader(new InputStreamReader(p.getInputStream())).readLine();
        p.destroy();
        return s;
    }

    private static String ask(String call) throws Exception {
        String[] ended = new String[1];
        Thread.startVirtualThread(() -> {
            try {
                CALLS.get(call).go();
                ended[0] = "it returned";
            } catch (Throwable e) {
                ended[0] = e.toString();
            }
        });
        Thread.sleep(2000);
        CountDownLatch ran = new CountDownLatch(1);
        Thread.startVirtualThread(ran::countDown);
        boolean runs = ran.await(1500, TimeUnit.MILLISECONDS);
        return ended[0] != null ? ended[0] : runs ? "runs" : "waits";
    }

    private static ProcessBuilder java(String what, String argument, String... flags) {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        command.addAll(List.of(flags));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), "Carrier", what, argument));
        return new ProcessBuilder(command).redirectErrorStream(true);
    }

    /** One that says nothing, reads nothing and ends after a while. */
    private static Process child() throws IOException {
        return keep(java("sleep", "").start());
    }

    private static Socket connected() throws IOException {
        return new Socket(LOOPBACK, keep(new ServerSocket(0, 5, LOOPBACK)).getLocalPort());
    }

    private static void fill(OutputStream o) throws IOException {
        while (true) {
            o.write(MUCH);
        }
    }

    private static String fifo() throws Exception {
        String f = Files.createTempDirectory("fifo").resolve("f").toString();
        if (new ProcessBuilder("mkfifo", f).start().waitFor() != 0) {
            throw new IOException("no fifo");
        }
        return f;
    }

    /** One that is open at both ends, so that opening it doesn't wait. */
    private static String heldFifo() throws Exception {
        String f = fifo();
        keep(new RandomAccessFile(f, "rw"));
        return f;
    }

    private static <T> T keep(T t) {
        KEPT.add(t);
        return t;
    }
}
