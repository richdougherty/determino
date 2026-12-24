package nz.rd.determino.internal.jdk;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * {@code ProcessHandle.current()} in a run: the simulated process, which has an id, no parent or children that it can see,
 * and nothing to say of its command line. What the JDK refuses for the current process, this refuses with the same words.
 */
public record RunProcess(long pid) implements ProcessHandle {
    private record NoInfo() implements Info {
        @Override
        public Optional<String> command() {
            return Optional.empty();
        }

        @Override
        public Optional<String> commandLine() {
            return Optional.empty();
        }

        @Override
        public Optional<String[]> arguments() {
            return Optional.empty();
        }

        @Override
        public Optional<Instant> startInstant() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> totalCpuDuration() {
            return Optional.empty();
        }

        @Override
        public Optional<String> user() {
            return Optional.empty();
        }

        @Override
        public String toString() {
            return "[]";
        }
    }

    @Override
    public Optional<ProcessHandle> parent() {
        return Optional.empty();
    }

    @Override
    public Stream<ProcessHandle> children() {
        return Stream.empty();
    }

    @Override
    public Stream<ProcessHandle> descendants() {
        return Stream.empty();
    }

    @Override
    public Info info() {
        return new NoInfo();
    }

    @Override
    public CompletableFuture<ProcessHandle> onExit() {
        throw new IllegalStateException("onExit for current process not allowed");
    }

    @Override
    public boolean supportsNormalTermination() {
        return true;
    }

    @Override
    public boolean destroy() {
        throw new IllegalStateException("destroy of current process not allowed");
    }

    @Override
    public boolean destroyForcibly() {
        throw new IllegalStateException("destroy of current process not allowed");
    }

    @Override
    public boolean isAlive() {
        return true;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(pid);
    }

    @Override
    public int compareTo(ProcessHandle other) {
        return Long.compare(pid, ((RunProcess) other).pid);
    }

    @Override
    public String toString() {
        return Long.toString(pid);
    }
}
