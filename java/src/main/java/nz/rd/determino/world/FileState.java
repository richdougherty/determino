package nz.rd.determino.world;

import java.util.OptionalLong;

/**
 * A file, directory, or symbolic link of a machine's disk, as programs see it and as a power failure now would leave it:
 * one entry of {@link Machine#listFiles}.
 *
 * @param path its path, with {@code /} between names on every system
 * @param inode its number on the disk
 * @param type {@code file}, {@code directory}, or {@code symlink}
 * @param mode the permission bits
 * @param links how many names lead to it
 * @param user the number of the user that owns it
 * @param group the number of the group that owns it
 * @param size its size in bytes
 * @param dirtyPages how many of its pages in the page cache differ from the disk
 * @param isDurable whether a power failure now would leave the name, contents, mode, and owner as they are
 * @param durableSize its size after a power failure now; empty if there would be no file of this name
 * @param isUnlinked whether programs no longer see it, but a power failure now would bring it back
 * @param shown all of it as one line of text
 */
public record FileState(
        String path,
        long inode,
        String type,
        int mode,
        int links,
        int user,
        int group,
        long size,
        int dirtyPages,
        boolean isDurable,
        OptionalLong durableSize,
        boolean isUnlinked,
        String shown) {
    @Override
    public String toString() {
        return shown;
    }
}
