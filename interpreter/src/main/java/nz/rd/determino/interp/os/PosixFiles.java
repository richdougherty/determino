package nz.rd.determino.interp.os;

/**
 * A file system that keeps what POSIX and the Linux manual pages promise and nothing more: the weakest one a program
 * for "any Unix" must stand. It is Linux's here unless another is chosen.
 *
 * <p>A sync of a file stores its content (D1) and not its name; a sync of a directory stores that directory's entry
 * changes (D2). Of the entry changes not stored, a crash may keep any, not only the first so many (C2: "a later
 * operation may be stored and an earlier one not"), and a rename is two of them, so it may be left half done, the new
 * name made and the old not removed (C1).
 *
 * <p>A write-out that the disk refuses is told once to each descriptor by its next sync, and the file then counts as
 * written; a full disk refuses the write that would make a file longer, and lets a new empty file be made (D7 and
 * the facts page linux-failing-disk.md: ext4 in its three modes, XFS and btrfs without copy-on-write agreed on the
 * first; the full disk is as ext4 and btrfs have it, XFS refusing already the open). Measured on Linux only: under
 * another system this file system carries Linux's answers with it.
 *
 * <p>Our reading: the other half of a rename alone (the old name removed and the new not made) is also left possible,
 * since C2 puts no order on the two.
 */
public class PosixFiles extends FileSystem {
    public PosixFiles(PathRules paths, Clock clock, String workingDirectory, String... directories) {
        super(paths, clock, workingDirectory, directories);
    }

    @Override
    protected boolean namesDifferByCase() {
        return true;
    }

    @Override
    protected boolean aSyncReachesTheStore(Sync how, boolean writable) {
        return true; // D1
    }

    @Override
    protected boolean aSyncStoresEveryName() {
        return false; // D2
    }

    @Override
    protected boolean knowsAFailingDisk() {
        return true; // D7; linux-failing-disk.md
    }

    @Override
    protected boolean namesAreStoredInOrder() {
        return false; // C2
    }

    @Override
    protected boolean aRenameIsStoredWhole() {
        return false; // C1
    }
}
