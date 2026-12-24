package examples.promise;

import java.util.function.Function;
import java.util.function.Supplier;

/** Scala's Try, cut down. */
public sealed interface Try<T> {
    record Success<T>(T value) implements Try<T> {}

    record Failure<T>(Throwable error) implements Try<T> {}

    static <T> Try<T> of(Supplier<T> body) {
        try {
            return new Success<>(body.get());
        } catch (Throwable e) {
            return new Failure<>(e);
        }
    }

    default <U> Try<U> map(Function<T, U> f) {
        return switch (this) {
            case Success<T> s -> Try.of(() -> f.apply(s.value()));
            case Failure<T> e -> new Failure<>(e.error());
        };
    }
}
