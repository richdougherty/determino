package examples.promise;

/** Scala's ExecutionContext, cut down. */
public interface ExecutionContext {
    void execute(Runnable task);

    /** Runs tasks immediately on the calling thread (Scala's ExecutionContext.parasitic). */
    ExecutionContext PARASITIC = Runnable::run;
}
