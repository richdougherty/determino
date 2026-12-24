package nz.rd.determino.internal.engine;

import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;

/**
 * An oracle that never looks at {@link Choice.Next#blocked}: the engine gives it an empty list there, and saves going
 * over every thread that waits at every choice. For the engine's own; one that wraps another isn't one.
 */
public interface Unwatching extends Oracle {}
