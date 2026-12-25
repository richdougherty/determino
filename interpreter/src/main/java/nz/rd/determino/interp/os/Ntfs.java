package nz.rd.determino.interp.os;

/**
 * Windows' file system (NTFS), by Microsoft's pages as files.md reads them.
 *
 * <p>A file that is open keeps its name: a delete or rename is refused while a descriptor has the file without
 * leave for others to delete (java.io's streams give none, NIO's channels do: M12; measured, the facts page
 * mac-windows.md section 1). With leave, a delete takes the name away at once: it can be given to another file, the
 * directory can be deleted, and the open descriptor still reads (the same page, row "Files.delete", Windows 11;
 * R6 has the older behaviour, the name staying until the last close, which {@link FileSystem} can still do and
 * nothing here asks for). No leave helps a rename that would replace an open file, nor a rename of a directory with
 * an open file in it: both are denied (rows "ATOMIC_MOVE", "File.renameTo another onto it", "Files.move of its
 * directory"). A flush
 * (FlushFileBuffers) stores the file's content (D8), but only through a descriptor that can write: on a read-only one
 * it does nothing and says nothing (M1, inferred in the spec, not run). A directory cannot be opened to be flushed
 * (M9, expected in the spec, not run).
 *
 * <p>Our reading, where the pages are open (corpus F107, F109): name changes are stored in order (NTFS logs its
 * metadata: F106); a flush of a file stores, with its content, every name change so far (F105: "data and metadata"),
 * there being no other way to store one; a rename onto a name is, in the store, the old file's removal and then the
 * rename, so that a crash may leave no file at the name, since no page claims a replace is atomic over a crash (C9).
 * Names that differ only by case are one name, kept as first given (no page read states it).
 *
 * <p>Left out: a file made longer has undefined content on Windows, not zeros (R7); here zeros. Sharing modes other
 * than delete (corpus F115), mandatory locks (R10), the last-write time's lag (F120), mapped files (which the same
 * page's third column is about), the names Windows reads its own way (NUL, a dot or space at the end, a colon).
 */
public final class Ntfs extends FileSystem {
    public Ntfs(PathRules paths, Clock clock, String workingDirectory, String... directories) {
        super(paths, clock, workingDirectory, directories);
    }

    @Override
    protected boolean namesDifferByCase() {
        return false;
    }

    @Override
    protected boolean aSyncReachesTheStore(Sync how, boolean writable) {
        return writable; // D8, M1
    }

    @Override
    protected boolean aSyncStoresEveryName() {
        return true;
    }

    @Override
    protected boolean namesAreStoredInOrder() {
        return true;
    }

    @Override
    protected boolean aRenameIsStoredWhole() {
        return true;
    }

    @Override
    protected boolean aReplaceRemovesTheOldFileFirst() {
        return true; // C9
    }

    @Override
    protected boolean openFilesKeepTheirNames() {
        return true; // R6
    }

    @Override
    protected boolean aDeleteWaitsForTheLastClose() {
        return false; // mac-windows.md section 1, row "Files.delete": the name is free at once
    }

    @Override
    protected boolean anOpenFileCanBeReplaced() {
        return false; // mac-windows.md section 1, rows "ATOMIC_MOVE" and "File.renameTo another onto it": denied, however it was opened
    }

    @Override
    protected boolean aDirectoryWithOpenFilesCanBeRenamed() {
        return false; // mac-windows.md section 1, row "Files.move of its directory"
    }

    @Override
    protected boolean aDirectoryCanBeOpened() {
        return false; // M9
    }
}
