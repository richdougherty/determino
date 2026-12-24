/*
 * Derived from Scala 2.13's scala.concurrent.impl.Promise (https://github.com/scala/scala),
 * Copyright EPFL and Lightbend, Inc., licensed under the Apache License 2.0. Translated to Java and cut down.
 */
package examples.promise;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A Java translation of Scala 2.13's {@code scala.concurrent.impl.Promise.DefaultPromise}, cut
 * down to its concurrency core: the state is a single {@link AtomicReference} holding either the
 * {@link Try} result, the {@link Callbacks} waiting for it, or a {@link Link} to another promise
 * this one has been linked to by {@code flatMap}. Methods follow the Scala original closely,
 * with its tail recursion turned into loops.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class DefaultPromise<T> extends AtomicReference<Object> {

    // ---- state: callbacks ----

    interface Callbacks {}

    /** A callback and where to run it. Scala's Transformation, minus the built-in combinators. */
    static final class Transformation<F> implements Callbacks, Runnable {
        final Consumer<Try<F>> body;
        final ExecutionContext ec;
        Try<F> arg;

        Transformation(Consumer<Try<F>> body, ExecutionContext ec) {
            this.body = body;
            this.ec = ec;
        }

        void submitWithValue(Try<F> resolved) {
            arg = resolved;
            ec.execute(this);
        }

        @Override
        public void run() {
            Try<F> v = arg;
            arg = null;
            body.accept(v);
        }
    }

    /** The empty set of callbacks: the initial state. Like Scala's, harmless if ever submitted. */
    static final Transformation<Object> NOOP = new Transformation<>(t -> {}, ExecutionContext.PARASITIC);

    static final class ManyCallbacks implements Callbacks {
        final Transformation<?> first;
        final Callbacks rest;

        ManyCallbacks(Transformation<?> first, Callbacks rest) {
            this.first = first;
            this.rest = rest;
        }
    }

    // ---- state: links ----

    /** Points (eventually) at the root promise this one now delegates to. */
    static final class Link<T> extends AtomicReference<DefaultPromise<T>> {
        Link(DefaultPromise<T> to) {
            super(to);
        }

        /** The current root, compressing the path to it; or {@code owner}, completed, if the chain ends in a result. */
        DefaultPromise<T> promise(DefaultPromise<T> owner) {
            DefaultPromise<T> c = get();
            return compressed(c, c, owner);
        }

        private DefaultPromise<T> compressed(DefaultPromise<T> current, DefaultPromise<T> target, DefaultPromise<T> owner) {
            while (true) {
                Object value = target.get();
                if (value instanceof Callbacks) {
                    if (compareAndSet(current, target)) {
                        return target; // Link
                    }
                    current = get();
                } else if (value instanceof Link<?> l) {
                    target = ((Link<T>) l).get();
                } else {
                    owner.unlink((Try<T>) value);
                    return owner;
                }
            }
        }
    }

    // ---- unsafe fast-path cache (only used by Bug.UNSAFE_CACHE) ----

    private Object cachedValue;
    private boolean cachedDone;

    public DefaultPromise() {
        super(NOOP);
    }

    DefaultPromise(Try<T> result) {
        super(result);
    }

    // ---- public API ----

    public static <T> DefaultPromise<T> successful(T value) {
        return new DefaultPromise<>(new Try.Success<>(value));
    }

    /** Scala's Future.apply. */
    public static <T> DefaultPromise<T> future(Supplier<T> body, ExecutionContext ec) {
        DefaultPromise<T> p = new DefaultPromise<>();
        ec.execute(() -> p.tryComplete(Try.of(body)));
        return p;
    }

    public final void onComplete(Consumer<Try<T>> f, ExecutionContext ec) {
        dispatchOrAddCallbacks(get(), new Transformation<>(f, ec));
    }

    public final boolean tryComplete(Try<T> value) {
        Object state = get();
        return !(state instanceof Try) && tryComplete0(state, value);
    }

    public final boolean isCompleted() {
        if (Bug.is(Bug.UNSAFE_CACHE)) {
            return cachedDone;
        }
        return value0() != null;
    }

    /** The result, or null if not completed yet. */
    public final Try<T> value() {
        if (Bug.is(Bug.UNSAFE_CACHE) && cachedDone) {
            return (Try<T>) cachedValue;
        }
        return value0();
    }

    /** What the raw state is right now (Callbacks, Link or a Try), without following or compressing links. */
    public final String stateKind() {
        Object state = get();
        return state instanceof Link ? "Link" : state instanceof Try ? "Try" : "Callbacks";
    }

    /** The promise this one's Link points at right now, without following or compressing; null if not a Link. */
    public final DefaultPromise<T> linkedTo() {
        return get() instanceof Link<?> l ? ((Link<T>) l).get() : null;
    }

    public final <U> DefaultPromise<U> map(Function<T, U> f, ExecutionContext ec) {
        DefaultPromise<U> result = new DefaultPromise<>();
        onComplete(t -> result.tryComplete(t.map(f)), ec);
        return result;
    }

    public final <U> DefaultPromise<U> flatMap(Function<T, DefaultPromise<U>> f, ExecutionContext ec) {
        DefaultPromise<U> result = new DefaultPromise<>();
        onComplete(t -> {
            if (t instanceof Try.Failure<T> failure) {
                result.tryComplete(new Try.Failure<>(failure.error()));
                return;
            }
            DefaultPromise<U> inner;
            try {
                inner = f.apply(((Try.Success<T>) t).value());
            } catch (Throwable e) {
                result.tryComplete(new Try.Failure<>(e));
                return;
            }
            inner.linkRootOf(result, null);
        }, ec);
        return result;
    }

    // ---- the core, after Scala ----

    private Try<T> value0() {
        DefaultPromise<T> p = this;
        while (true) {
            Object state = p.get();
            if (state instanceof Try) {
                return (Try<T>) state;
            } else if (state instanceof Link<?> l) {
                p = ((Link<T>) l).promise(p);
            } else {
                return null;
            }
        }
    }

    final boolean tryComplete0(Object state, Try<T> resolved) {
        DefaultPromise<T> p = this;
        while (true) {
            if (state instanceof Callbacks cbs) {
                if (Bug.is(Bug.DOUBLE_DISPATCH)) {
                    if (cbs != NOOP) {
                        submitWithValue(cbs, resolved);
                    }
                    if (p.compareAndSet(state, resolved)) {
                        return true;
                    }
                } else if (p.compareAndSet(state, resolved)) {
                    if (Bug.is(Bug.UNSAFE_CACHE)) {
                        p.cachedValue = resolved;
                        p.cachedDone = true;
                    }
                    if (cbs != NOOP) {
                        submitWithValue(cbs, resolved);
                    }
                    return true;
                }
                state = p.get();
            } else if (state instanceof Link<?> l) {
                DefaultPromise<T> root = ((Link<T>) l).promise(p);
                if (root == p) {
                    return false; // We hit a completed promise in the chain.
                }
                if (Bug.is(Bug.TRUST_ROOT)) {
                    Object rootState = root.get();
                    if (rootState instanceof Try || !root.compareAndSet(rootState, resolved)) {
                        return false;
                    }
                    if (rootState instanceof Callbacks cbs && cbs != NOOP) {
                        submitWithValue(cbs, resolved);
                    }
                    return true;
                }
                p = root;
                state = p.get();
            } else {
                return false;
            }
        }
    }

    private <C extends Callbacks> C dispatchOrAddCallbacks(Object state, C callbacks) {
        DefaultPromise<T> p = this;
        while (true) {
            if (state instanceof Try) {
                submitWithValue(callbacks, (Try<T>) state);
                return callbacks;
            } else if (state instanceof Callbacks cbs) {
                Object next = cbs != NOOP ? concat(callbacks, cbs) : callbacks;
                if (Bug.is(Bug.LOST_CALLBACK)) {
                    p.set(next);
                    return callbacks;
                }
                if (p.compareAndSet(state, next)) {
                    return callbacks;
                }
                state = p.get();
            } else {
                p = ((Link<T>) state).promise(p);
                state = p.get();
            }
        }
    }

    /** Makes {@code target} the root this promise delegates to. Called on the promise flatMap's function returned. */
    final void linkRootOf(DefaultPromise<T> target, Link<T> link) {
        DefaultPromise<T> self = this;
        while (self != target) {
            Object state = self.get();
            if (state instanceof Try) {
                if (!target.tryComplete0(target.get(), (Try<T>) state)) {
                    throw new IllegalStateException("Cannot link completed promises together");
                }
                return;
            } else if (state instanceof Callbacks cbs) {
                Link<T> l = link != null ? link : new Link<>(target);
                DefaultPromise<T> p = l.promise(self);
                if (self != p && self.compareAndSet(state, l)) {
                    // "Noop-check is important here"
                    if (state != NOOP && !Bug.is(Bug.LINK_DROPS_CALLBACKS)) {
                        p.dispatchOrAddCallbacks(p.get(), cbs);
                    }
                    return;
                }
                target = p;
                link = l;
            } else {
                self = ((Link<T>) state).promise(self);
            }
        }
    }

    final void unlink(Try<T> resolved) {
        DefaultPromise<T> p = this;
        while (true) {
            Object state = p.get();
            if (state instanceof Link<?> l) {
                p = p.compareAndSet(state, resolved) ? ((Link<T>) l).get() : p;
            } else {
                p.tryComplete0(state, resolved);
                return;
            }
        }
    }

    private static Callbacks concat(Callbacks left, Callbacks right) {
        while (left instanceof ManyCallbacks m) {
            right = new ManyCallbacks(m.first, right);
            left = m.rest;
        }
        return new ManyCallbacks((Transformation<?>) left, right);
    }

    private static void submitWithValue(Callbacks callbacks, Try resolved) {
        Callbacks c = callbacks;
        while (c instanceof ManyCallbacks m) {
            submit(m.first, resolved);
            c = m.rest;
        }
        submit((Transformation) c, resolved);
    }

    private static void submit(Transformation t, Try resolved) {
        t.submitWithValue(resolved);
    }
}
