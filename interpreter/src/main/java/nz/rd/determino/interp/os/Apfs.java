package nz.rd.determino.interp.os;

/**
 * macOS's file system (APFS), by Apple's manual pages as files.md reads them.
 *
 * <p>fsync and fdatasync are not D1 here: they hand the data to the drive, which may hold it and write it out of
 * order, so after them a crash may still leave any content the file had since the last full flush (D5). The full
 * flush (F_FULLFSYNC, which is what FileChannel.force asks for on macOS: M1) stores the file, and with it what
 * earlier plain syncs handed to the same drive (corpus F122). A rename onto a name leaves some file at that name
 * even over a crash, the old or the new, with nothing promised of the new one's content (C8).
 *
 * <p>Our reading, where the pages are open (D2 for APFS, corpus F131): name changes are stored in order and a rename
 * whole (its metadata is copy-on-write: F128); a full flush of any file or directory stores every name change so far,
 * being a flush of the whole drive; a plain sync of a directory promises as little as one of a file. Names that
 * differ only by case are one name, kept as first given (the usual APFS; no page read states it). Apple calls even
 * the full flush "best effort" (D5): here it is taken to work.
 */
public final class Apfs extends FileSystem {
    public Apfs(PathRules paths, Clock clock, String workingDirectory, String... directories) {
        super(paths, clock, workingDirectory, directories);
    }

    @Override
    protected boolean namesDifferByCase() {
        return false;
    }

    @Override
    protected boolean aSyncReachesTheStore(Sync how, boolean writable) {
        return how == Sync.FULL; // D5
    }

    @Override
    protected boolean aSyncStoresEveryName() {
        return true;
    }

    @Override
    protected boolean aSyncStoresWhatWasHandedOver() {
        return true; // F122
    }

    @Override
    protected boolean namesAreStoredInOrder() {
        return true;
    }

    @Override
    protected boolean aRenameIsStoredWhole() {
        return true; // C8
    }
}
