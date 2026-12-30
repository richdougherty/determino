package nz.rd.determino.world;

import java.util.List;

/**
 * A block of memory outside the heap, or a mapping of a file.
 *
 * @param address the address of its first byte
 * @param size its size in bytes
 * @param mapped whether it is a mapping of a file; otherwise it comes from {@code Unsafe.allocateMemory}, as do direct
 *     buffers and arenas
 * @param thread the name of the thread that allocated or mapped it
 * @param calls the active calls of that thread then, innermost first and at most 16
 */
public record NativeBlock(long address, long size, boolean mapped, String thread, List<String> calls) {}
