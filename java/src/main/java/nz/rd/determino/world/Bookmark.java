package nz.rd.determino.world;

import java.util.Optional;

/**
 * A named place in a world's history: an entry of {@link World#bookmarks}.
 *
 * @param name its name
 * @param step how many steps threads had done by then, as {@code step} of an access counts them
 * @param note what was written about it, or an empty string
 * @param thread the thread to look at there, if one was given
 */
public record Bookmark(String name, long step, String note, Optional<EmulatedThread> thread) {}
