import java.util.concurrent.*;
import java.util.concurrent.StructuredTaskScope.*;
/** Structured concurrency of 25. */
class Joined {
    static int slow(int n) throws InterruptedException { Thread.sleep(n * 10); return n; }
    void main() throws Exception {
        try (var scope = StructuredTaskScope.open(Joiner.<Integer>allSuccessfulOrThrow())) {
            var a = scope.fork(() -> slow(3)); var b = scope.fork(() -> slow(1));
            IO.println(scope.join().map(Subtask::get).toList() + " " + a.state() + b.state());
        }
        try (var scope = StructuredTaskScope.open(Joiner.<Integer>anySuccessfulResultOrThrow())) {
            scope.fork(() -> slow(500)); scope.fork(() -> slow(2)); IO.println(scope.join());
        }
        try (var scope = StructuredTaskScope.open()) {
            scope.fork(() -> { throw new IllegalStateException("no"); }); var o = scope.fork(() -> slow(500));
            try { scope.join(); } catch (FailedException e) { IO.println(e + " " + o.state()); }
        }
        try (var scope = StructuredTaskScope.open(Joiner.<Integer>awaitAll(), c -> c.withTimeout(java.time.Duration.ofMillis(50)).withName("t"))) {
            scope.fork(() -> slow(500));
            try { scope.join(); } catch (StructuredTaskScope.TimeoutException e) { IO.println(e); }
        }
    }
}
