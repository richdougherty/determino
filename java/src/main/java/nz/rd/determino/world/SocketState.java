package nz.rd.determino.world;

import java.util.List;

/**
 * A socket with its buffers and the threads that use it: one entry of {@link World#sockets}.
 *
 * @param machine the number of its machine
 * @param number its number there, as the steps {@code arrive} and {@code reset} name it
 * @param state its state, such as {@code listening} or {@code connected}
 * @param isDatagram whether it is a UDP socket
 * @param local its address and port
 * @param remote the address and port of the other end, or an empty string
 * @param receiveBuffer bytes that arrived and that the program has not read
 * @param unsent bytes that the program has written and that have not arrived at the other end
 * @param acceptQueue of a listener: how many connections wait to be accepted
 * @param backlog of a listener: how many may
 * @param readers threads blocked until there is something to read
 * @param writers threads blocked until there is room to write
 */
public record SocketState(
        int machine,
        int number,
        String state,
        boolean isDatagram,
        String local,
        String remote,
        long receiveBuffer,
        long unsent,
        int acceptQueue,
        int backlog,
        List<EmulatedThread> readers,
        List<EmulatedThread> writers) {}
