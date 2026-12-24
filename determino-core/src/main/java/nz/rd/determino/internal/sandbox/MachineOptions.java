package nz.rd.determino.internal.sandbox;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import nz.rd.determino.Fault;
import nz.rd.determino.NetworkInterfaces;

/**
 * The machine's settings a scenario keeps as it is configured, as one immutable value: which threads are interrupted
 * from outside, the hash salt behind identity hashes and seeds, injected faults, the network's capacity, latency,
 * datagram loss and duplication, resets, partitions and interfaces, and the collector's frequency and heap. Each of the
 * named methods ({@link #interrupting}, {@link #salted}, {@link #resets} and the rest) returns a copy with one setting
 * changed, and the constructor checks every setting, so a bad value fails where the scenario sets it. A run's machine
 * gets them in its {@link MachineConfig}, with what the run works out from the rest of the settings.
 *
 * @param netCapacity how many bytes a connection holds one way, in flight or unread at the other end (0: no limit)
 * @param netResets the chance that a connection resets at each read that has data and each write ({@link Net})
 * @param gc the chance of a collection at each allocation (0: only at {@code System.gc()}; -1: the collector is off)
 */
public record MachineOptions(
        Predicate<String> interruptible,
        long hashSalt,
        Set<Fault> faults,
        double faultProbability,
        Predicate<String> faultThreads,
        int netCapacity,
        long latencyMin,
        long latencyMax,
        double datagramLoss,
        double datagramDuplication,
        double gc,
        long heap,
        double netResets,
        double partitions,
        List<Long> partitionMillis,
        NetworkInterfaces interfaces) {
    public static final MachineOptions NONE = new MachineOptions(
            null, 0, Set.of(), 0, null, 0, 0, 0, 0, 0, -1, 0, 0, 0, List.of(), NetworkInterfaces.TYPICAL);

    public MachineOptions {
        probability("fault", faultProbability);
        probability("datagram loss", datagramLoss);
        probability("datagram duplication", datagramDuplication);
        probability("reset", netResets);
        probability("partition", partitions);
        if (gc != -1) {
            probability("garbage collection", gc);
        }
        if (netCapacity < 0) {
            throw new IllegalArgumentException(
                    "network capacity " + netCapacity + ": must be at least 0 (0: no limit)");
        }
        if (latencyMin < 0 || latencyMax < latencyMin) {
            throw new IllegalArgumentException(
                    "network latency " + latencyMin + ".." + latencyMax + " ms: needs 0 <= min <= max");
        }
        if (heap < 0) {
            throw new IllegalArgumentException("heap of " + heap + " bytes: must be positive");
        }
        for (long millis : partitionMillis) {
            if (millis <= 0) {
                throw new IllegalArgumentException("partition of " + millis + " ms: must be positive");
            }
        }
    }

    private static void probability(String what, double p) {
        if (!(p >= 0 && p <= 1)) {
            throw new IllegalArgumentException(what + " probability " + p + ": must be between 0 and 1");
        }
    }

    public MachineOptions interrupting(Predicate<String> who) {
        return new MachineOptions(
                who,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions salted(long salt) {
        return new MachineOptions(
                interruptible,
                salt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions capacity(int bytes) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                bytes,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions latency(long minMillis, long maxMillis) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                minMillis,
                maxMillis,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions datagrams(double loss, double duplication) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                loss,
                duplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions faulting(double probability, Predicate<String> who, Set<Fault> kinds) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                Set.copyOf(kinds),
                probability,
                who,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    /** Garbage collections: at {@code System.gc()}, and with this chance at each allocation (0: only when asked for). */
    public MachineOptions collecting(double probability) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                probability,
                heap,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    /** A heap of this many bytes, for the run's own collector to keep to (0: no limit). */
    public MachineOptions heap(long bytes) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                bytes,
                netResets,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions resets(double probability) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                probability,
                partitions,
                partitionMillis,
                interfaces);
    }

    public MachineOptions partitioning(double probability, long... millis) {
        if (probability > 0 && millis.length == 0) {
            throw new IllegalArgumentException(
                    "partitions with probability " + probability + " need at least one duration");
        }
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                probability,
                Arrays.stream(millis).boxed().toList(),
                interfaces);
    }

    public MachineOptions interfaces(NetworkInterfaces preset) {
        return new MachineOptions(
                interruptible,
                hashSalt,
                faults,
                faultProbability,
                faultThreads,
                netCapacity,
                latencyMin,
                latencyMax,
                datagramLoss,
                datagramDuplication,
                gc,
                heap,
                netResets,
                partitions,
                partitionMillis,
                Objects.requireNonNull(preset));
    }
}
