package nz.rd.determino.interp.os;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Linux's ext4 in its usual mode ("ordered"), by what was found of it (files.md C3, C5, C6) on top of the manual
 * pages' rules. Choose it with -Dinterp.fs=ext4.
 *
 * <p>Directory operations are each stored whole, and in order (C5): a crash keeps the first so many of the name
 * changes not yet stored, and a rename is never half done. A sync of a directory stores its names (D2). A sync of a
 * file stores its content (D1) and, against the manual page's warning, its name as well, with the directories made
 * for it: after fsync of a new file returned, the file was there in every state rebuilt, also in new directories
 * never synced themselves (the facts page linux-crash.md, "After a sync returned"; ext4 in its three modes, XFS and
 * btrfs alike, kernels 6.8 and 7.0). An append not synced may leave the file at its new length with
 * zeros where the appended bytes should be (C3). A new file renamed over an old one without a sync may be left empty
 * or in part (C6), which follows here from the rules above.
 *
 * <p>Our reading: a sync of a directory stores the name changes up to that directory's last one, others' included,
 * since they are stored in order; a sync of a file likewise those up to the last that gave the file a name (the page
 * has it for a new file; for a file renamed and then synced it is this reading). Of the page's table, what needs
 * blocks is not here: a part of an append up to a block's end, one of two far overwrites of a file without the
 * other, a write torn within itself. Left out: that ext4 starts writing a file out when it is renamed over another (C6:
 * "a narrower window, not a closed one"), which changes how likely a loss is and not whether it can happen.
 */
public final class Ext4 extends PosixFiles {
    public Ext4(PathRules paths, Clock clock, String workingDirectory, String... directories) {
        super(paths, clock, workingDirectory, directories);
    }

    @Override
    protected boolean namesAreStoredInOrder() {
        return true; // C5
    }

    @Override
    protected boolean aSyncOfAFileStoresItsName() {
        return true; // linux-crash.md, "After a sync returned"
    }

    @Override
    protected boolean aRenameIsStoredWhole() {
        return true; // C5
    }

    @Override
    protected List<byte[]> contentsACrashMayLeave(byte[] stored, List<byte[]> since) {
        List<byte[]> all = new ArrayList<>();
        all.add(stored);
        byte[] before = stored;
        for (byte[] after : since) {
            all.add(after);
            // C3: the length of an append stored, and its bytes not.
            if (after.length > before.length && Arrays.equals(before, Arrays.copyOf(after, before.length))) {
                all.add(Arrays.copyOf(before, after.length));
            }
            before = after;
        }
        return all;
    }
}
