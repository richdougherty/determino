package nz.rd.determino.internal.sandbox;

import java.nio.ByteOrder;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * Accesses to a primitive array that are not one whole element of the array's own type: a long put into a
 * {@code byte[]}, part of an element, an unaligned access across two, or an element read as another type of its
 * width. It turns each into reads and writes of the elements it covers (and, where the access is aligned and wide,
 * of one location standing for the whole span), through the memory model or the X86_64 store buffer, and computes
 * the JDK's read-modify-writes on the bytes.
 */
final class ByteSpans {
    private final Machine machine;

    ByteSpans(Machine machine) {
        this.machine = machine;
    }

    /**
     * An access to a primitive array that isn't one whole element of the array's own type: wider than an element (a
     * long put into a byte[], as Netty's and Agrona's heap buffers do), part of one, across two (unaligned), or one
     * element read as another type of its width (a float as an int). The elements it covers are each read or
     * written through the model in the access's mode, in the machine's byte order ({@code swap}: the other one), so
     * a plain reader of the elements can see some of them stale; a write of part of an element writes the whole
     * element, its other bytes as memory holds them. Under X86_64, a store of any mode but volatile waits in the
     * thread's buffer (x86's mov), and a load reads the thread's buffered stores to the bytes first.
     *
     * <p>Whole elements aligned to the access's own width (wider than one element) are single-copy atomic, as
     * HotSpot's are: they are also one location of their own to the model ({@code [first..last]}, holding the bits),
     * which a wide write writes and a wide read reads, so the read sees one write's value whole, never bytes of two.
     * That location is kept in step with the elements: a narrow write to one of them reaches it as a write seen by all
     * (the latest bytes, never stale, and no happens-before from the narrow writer). An access across elements not
     * aligned to its width is one step on memory under SEQUENTIAL and X86_64, as x86 makes one within a cache line; with
     * {@link MachineConfig.MemoryConfig#unalignedTearing} or {@link MachineConfig.MemoryConfig#wordTearing} it is a step per element it covers, as one across a cache line
     * may be.
     *
     * <p>A compare-and-set, exchange or get-and-update is one locked step on memory, computed here on the bytes as
     * the JDK's own code computes it (a sub-word one on the aligned word holding it): of that location when aligned
     * and wide, else of the one element it is within (a byte CAS in an int, an int CAS on a float). One not aligned
     * to its own width is atomic under SEQUENTIAL and X86_64 (x86's lock prefix, even across cache lines), and refused under
     * the JMM and ARM: AArch64 faults on an unaligned exclusive or atomic (outside FEAT_LSE2's 16-byte granule,
     * which an offset into an array can't promise).
     *
     * @param at the access's offset from the array's base, in bytes
     * @param site the call that makes the access, whose class's code the scoped anomalies are decided by (a plain
     *     store's scheduling, a weak compare-and-set's spurious failure); null where it isn't known (through
     *     {@code Unsafe}): as for the whole program
     * @param loadSite the call's site for the model, by which an index is known: {@link AddressDependencies#UNSITED} or {@link
     *     AddressDependencies#UNSITED_ELEMENT} through {@code Unsafe}
     */
    Object spanning(
            Ctx ctx,
            Object array,
            long at,
            int scale,
            int width,
            String name,
            String what,
            Object[] args,
            boolean swap,
            Site site,
            int loadSite) {
        Class<?> type = array.getClass().getComponentType();
        String vh =
                UnsafeAccess.unsafeAccessMode(UnsafeAccess.sunToInternal(name)).methodName();
        boolean reads = vh.startsWith("get") && !vh.startsWith("getAnd");
        boolean writes = vh.startsWith("set");
        int first = (int) (at / scale);
        int last = (int) ((at + width - 1) / scale);
        int n = last - first + 1;
        boolean ownAligned = (nz.rd.determino.internal.host.HostUnsafe.arrayBaseOffset(array.getClass()) + at) % width
                == 0; // An array starts 8-byte aligned.
        boolean aligned = at % scale == 0 && width % scale == 0 && n > 1 && ownAligned;
        if (!reads && !writes && !ownAligned && machine.model != null) {
            machine.unsupported(
                    ctx,
                    what + ": an atomic " + vh
                            + " not aligned to its width, which AArch64 faults on (outside FEAT_LSE2's"
                            + " 16-byte granule, which an array offset can't promise) and the JMM leaves undefined; x86 (SEQUENTIAL, X86_64) makes it atomic");
        }
        if (writes) {
            long bits = Bytes.toBits(args[2]);
            if (type == boolean.class && (bits & Bytes.mask(width) & ~0x0101010101010101L) != 0) {
                machine.unsupported(ctx, what + ": a byte other than 0 or 1 into a boolean");
            }
        }
        Jmm.Mode jm = reads || writes ? Handles.vhMode(vh) : Handles.rmwMode(vh);
        if ((reads || writes)
                && n > 1
                && !ownAligned
                && machine.model == null
                && (machine.config.memory().unalignedTearing()
                        || machine.config.memory().wordTearing())
                && !machine.initialising(ctx)) {
            // Not single-copy atomic: a piece per element, each its own step, lowest address first.
            long bits = writes ? Bytes.swapped(Bytes.toBits(args[2]), width, swap) : 0;
            boolean little = SystemRt.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
            for (int i = first; i <= last; i++) {
                long from = Math.max(at, (long) i * scale);
                int w = (int) (Math.min(at + width, (long) (i + 1) * scale) - from);
                int shift = 8 * (int) (little ? from - at : at + width - from - w);
                if (writes) {
                    storeBytes(ctx, array, from, w, scale, jm, (bits >>> shift) & Bytes.mask(w), name, false, site);
                } else {
                    bits |= loadBytes(ctx, array, from, w, scale, jm, name, false, loadSite) << shift;
                }
            }
            return writes ? null : Bytes.fromBits(Bytes.swapped(bits, width, swap), name);
        }
        if (reads) {
            return Bytes.fromBits(
                    Bytes.swapped(loadBytes(ctx, array, at, width, scale, jm, name, aligned, loadSite), width, swap), name);
        }
        if (writes) {
            storeBytes(
                    ctx,
                    array,
                    at,
                    width,
                    scale,
                    jm,
                    Bytes.swapped(Bytes.toBits(args[2]), width, swap) & Bytes.mask(width),
                    name,
                    aligned,
                    site);
            return null;
        }
        // A compare-and-set, an exchange, a get-and-update: one locked step on the latest bytes.
        String location = machine.names.name(ctx, array) + "[" + first + (n > 1 ? ".." + last : "") + "]";
        machine.beforeReadModifyWrite(ctx, jm);
        Op op = covering(Op.change("Unsafe." + name, location), machine.names.name(ctx, array), first, last, true);
        machine.step(ctx, machine.barriers(op, Model.Accessing.READ_MODIFY_WRITE, jm));
        machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        long before = bytes(array, at, width, scale, first, n, null);
        long old = Bytes.swapped(before, width, swap);
        Object[] olds = new Object[n];
        for (int k = 0; k < n; k++) {
            olds[k] = machine.memory.element(array).get(array, first + k);
        }
        boolean compares = vh.contains("ompareAnd");
        boolean matches = compares && old == (Bytes.toBits(args[2]) & Bytes.mask(width));
        if (vh.startsWith("weakCompareAndSet")
                && machine.atomics.spurious(ctx, vh, matches, location, site == null ? -1 : site.codeId())) {
            return machine.tried(ctx, false);
        }
        long next = old;
        if (compares) {
            next = matches ? Bytes.toBits(args[3]) & Bytes.mask(width) : old;
        } else if (vh.startsWith("getAndSet")) {
            next = Bytes.toBits(args[2]) & Bytes.mask(width);
        } else if (vh.startsWith("getAndAdd")) {
            Object sum =
                    switch (Bytes.fromBits(old, name)) {
                        case Double d -> (Object)
                                (d + (Double) args[2]); // Each its own box: a switch would promote them all to double.
                        case Float f -> (Object) (f + (Float) args[2]);
                        default -> (Object) (old + Bytes.toBits(args[2]));
                    };
            next = Bytes.toBits(sum) & Bytes.mask(width);
        } else if (vh.startsWith("getAndBitwiseOr")) {
            next = old | Bytes.toBits(args[2]) & Bytes.mask(width);
        } else if (vh.startsWith("getAndBitwiseAnd")) {
            next = old & Bytes.toBits(args[2]) & Bytes.mask(width);
        } else if (vh.startsWith("getAndBitwiseXor")) {
            next = old ^ Bytes.toBits(args[2]) & Bytes.mask(width);
        } else {
            throw new UnsupportedOperationException("Unsafe." + name);
        }
        if (type == boolean.class && (next & ~0x0101010101010101L) != 0) {
            machine.unsupported(ctx, what + ": a byte other than 0 or 1 into a boolean");
        }
        long after = Bytes.swapped(next, width, swap);
        boolean wrote = !compares || matches; // The value already there too.
        if (after != before) {
            for (int k = 0; k < n; k++) {
                Object now = Bytes.withBytes(type, olds[k], first + k, scale, at, width, after);
                machine.memory.element(array).set(array, first + k, now);
                machine.compiler.readModifyWrote(ctx, array, "[" + (first + k) + "]", olds[k], now);
            }
        }
        Object result = compares && !vh.startsWith("compareAndExchange") ? (Object) matches : Bytes.fromBits(old, name);
        if (machine.model != null) {
            boolean init = machine.initialising(ctx);
            if (aligned) {
                machine.model.readModifyWrite(
                        ctx, array, "[" + first + ".." + last + "]", before, after, wrote, jm, -1, init, location);
                for (int k = 0; k < n; k++) {
                    Object now = machine.memory.element(array).get(array, first + k);
                    if (wrote) {
                        // Memory keeps the whole span's value: a read-modify-write is last in its coherence order.
                        machine.model.write(
                                ctx,
                                array,
                                "[" + (first + k) + "]",
                                olds[k],
                                now,
                                jm == Jmm.Mode.ACQUIRE ? Jmm.Mode.PLAIN : jm,
                                init,
                                -1);
                    }
                }
            } else {
                Object now = machine.memory
                        .element(array)
                        .get(array, first); // Within one element: an atomic on that element.
                machine.model.readModifyWrite(
                        ctx, array, "[" + first + "]", olds[0], now, wrote, jm, -1, init, location);
            }
        }
        return machine.tried(ctx, result);
    }

    /**
     * {@code op}, on the elements {@code first..last} of the array named {@code array}, touching each of them too: a
     * search knows by it that the step races with accesses of other widths there, whose steps name other locations.
     */
    static Op covering(Op op, String array, int first, int last, boolean changes) {
        if (first == last) {
            return op; // Its location is the element's.
        }
        for (int i = first; i <= last; i++) {
            String element = array + "[" + i + "]";
            op = changes ? op.changing(element) : op.using(element);
        }
        return op;
    }

    /**
     * One step that reads {@code width} bytes at {@code at} of a primitive array, in mode {@code jm}: through the
     * model, as the one location of their own if {@code whole} (see {@link #spanning}); else each element, under
     * X86_64 from the thread's own buffered stores first. In the machine's byte order.
     */
    private long loadBytes(
            Ctx ctx, Object array, long at, int width, int scale, Jmm.Mode jm, String name, boolean whole, int loadSite) {
        int first = (int) (at / scale);
        int last = (int) ((at + width - 1) / scale);
        int n = last - first + 1;
        String location = machine.names.name(ctx, array) + "[" + first + (n > 1 ? ".." + last : "") + "]";
        if (machine.model != null) {
            machine.drain(ctx); // A compiler barrier for ARM's loads through aliases, as before.
        }
        Op op = covering(Op.use("Unsafe." + name, location), machine.names.name(ctx, array), first, last, false);
        machine.step(ctx, machine.barriers(op, Model.Accessing.LOAD, jm));
        if (jm != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        }
        if (whole && machine.model != null) {
            if (!machine.initialising(ctx)) {
                String[] elements = new String[n];
                Object[] hold = new Object[n];
                for (int k = 0; k < n; k++) {
                    elements[k] = "[" + (first + k) + "]";
                    hold[k] = machine.memory.element(array).get(array, first + k);
                }
                machine.model.spanning(ctx, array, elements, hold, loadSite);
            }
            return (Long) machine.model.read(
                    ctx,
                    array,
                    "[" + first + ".." + last + "]",
                    bytes(array, at, width, scale, first, n, null),
                    jm,
                    loadSite,
                    null,
                    machine.initialising(ctx),
                    location,
                    null);
        }
        Object[] seen = new Object[n];
        for (int k = 0; k < n; k++) {
            int i = first + k;
            Object actual = machine.memory.element(array).get(array, i);
            if (machine.model == null) {
                Object own = machine.tso.forwarded(ctx, array, i, actual);
                seen[k] = own == Tso.NOT_BUFFERED ? actual : own;
            } else {
                seen[k] = machine.model.read(
                        ctx,
                        array,
                        "[" + i + "]",
                        actual,
                        jm,
                        loadSite,
                        null,
                        machine.initialising(ctx),
                        machine.names.name(ctx, array) + "[" + i + "]",
                        null);
            }
        }
        long bits = bytes(array, at, width, scale, first, n, seen);
        if (machine.model == null) {
            machine.compiler.loaded(ctx, bits, loadSite); // It may be an index.
        }
        return bits;
    }

    /**
     * One step that writes {@code width} bytes ({@code bits}, in the machine's byte order) at {@code at} of a
     * primitive array, in mode {@code jm}: under X86_64 into the thread's buffer, a volatile one then drained; else to
     * memory and through the model, to the one location of their own as well if {@code whole}. {@code site}: as for
     * {@link #spanning}.
     */
    private void storeBytes(
            Ctx ctx,
            Object array,
            long at,
            int width,
            int scale,
            Jmm.Mode jm,
            long bits,
            String name,
            boolean whole,
            Site site) {
        Class<?> type = array.getClass().getComponentType();
        int first = (int) (at / scale);
        int last = (int) ((at + width - 1) / scale);
        int n = last - first + 1;
        String location = machine.names.name(ctx, array) + "[" + first + (n > 1 ? ".." + last : "") + "]";
        Op op = covering(Op.change("Unsafe." + name, location), machine.names.name(ctx, array), first, last, true);
        if (machine.tso.on && !machine.initialising(ctx)) {
            machine.step(ctx, machine.tso.stored(ctx, op));
            if (jm != Jmm.Mode.PLAIN) {
                machine.compiler.barrier(ctx);
            }
            machine.tso.buffered(
                    ctx,
                    new Tso.Store(
                            site,
                            machine.world.nodes.node(ctx),
                            array,
                            first,
                            null,
                            location,
                            new Tso.Span(last, at, width, scale, bits),
                            null,
                            null),
                    jm == Jmm.Mode.PLAIN);
            machine.afterStore(ctx, jm); // HotSpot follows a volatile store with a locked instruction.
            return;
        }
        machine.drain(ctx);
        machine.step(ctx, machine.barriers(op, Model.Accessing.STORE, jm));
        if (jm != Jmm.Mode.PLAIN) {
            machine.compiler.barrier(ctx); // After the access: no later load is scheduled above an acquiring one.
        }
        long before = whole ? bytes(array, at, width, scale, first, n, null) : 0;
        Object[] old = new Object[n];
        for (int k = 0; k < n; k++) {
            old[k] = machine.memory.element(array).get(array, first + k);
            machine.memory
                    .element(array)
                    .set(array, first + k, Bytes.withBytes(type, old[k], first + k, scale, at, width, bits));
        }
        if (machine.model != null) {
            boolean init = machine.initialising(ctx);
            Object wholeHolds = null;
            if (whole) {
                Object wrote = bytes(array, at, width, scale, first, n, null);
                Object holds =
                        machine.model.write(ctx, array, "[" + first + ".." + last + "]", before, wrote, jm, init, -1);
                if (!Atomics.same(holds, wrote)) {
                    wholeHolds = holds; // Placed before later writes: memory keeps theirs, whole.
                }
            }
            for (int k = 0; k < n; k++) {
                int i = first + k;
                Object written = machine.memory.element(array).get(array, i);
                Object holds = machine.model.write(
                        ctx,
                        array,
                        "[" + i + "]",
                        old[k],
                        written,
                        jm == Jmm.Mode.ACQUIRE ? Jmm.Mode.PLAIN : jm,
                        init,
                        -1);
                if (whole) {
                    if (wholeHolds != null) {
                        machine.memory
                                .element(array)
                                .set(array, i, Bytes.withBytes(type, written, i, scale, at, width, (Long) wholeHolds));
                    }
                } else if (!Atomics.same(holds, written)) {
                    machine.memory.element(array).set(array, i, holds); // Placed before later writes.
                }
            }
        }
    }

    /**
     * The access's bits out of the elements it covers: {@code seen[k]} for element {@code first + k}, or (null)
     * what memory holds. In the machine's byte order; only the access's {@code width} bytes.
     */
    private long bytes(Object array, long at, int width, int scale, int first, int n, Object[] seen) {
        boolean little = SystemRt.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        long bits = 0;
        for (int j = 0; j < width; j++) {
            long abs = at + j;
            int k = (int) (abs / scale) - first;
            int b = (int) (abs % scale);
            long e = Bytes.toBits(seen == null ? machine.memory.element(array).get(array, first + k) : seen[k]);
            long octet = (e >>> (8 * (little ? b : scale - 1 - b))) & 0xff;
            bits |= octet << (8 * (little ? j : width - 1 - j));
        }
        return bits;
    }
}
