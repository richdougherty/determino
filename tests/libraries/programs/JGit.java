import java.nio.file.*;
import java.util.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.*;

/** A repository made, two commits, a branch, a merge; the names of commits are fixed by a fixed author and time. */
public class JGit {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("jgit");
        PersonIdent who = new PersonIdent("n", "m", new Date(1_000_000_000_000L), TimeZone.getTimeZone("UTC"));
        try (Git g = Git.init().setDirectory(d.toFile()).setInitialBranch("main").call()) {
            g.getRepository().getConfig().setBoolean("commit", null, "gpgsign", false);
            Files.writeString(d.resolve("f"), "one\n");
            g.add().addFilepattern("f").call();
            System.out.println(g.commit().setMessage("first").setAuthor(who).setCommitter(who).call().getName());
            g.checkout().setCreateBranch(true).setName("b").call();
            Files.writeString(d.resolve("g"), "two\n");
            g.add().addFilepattern("g").call();
            var second = g.commit().setMessage("second").setAuthor(who).setCommitter(who).call();
            g.checkout().setName("main").call();
            System.out.println(Files.exists(d.resolve("g")) + " " + g.merge().include(second).call().getMergeStatus() + " " + Files.exists(d.resolve("g")));
            Files.writeString(d.resolve("f"), "changed\n");
            System.out.println(g.status().call().getModified() + " " + g.branchList().call().size());
            for (var c : g.log().call()) System.out.println(c.getShortMessage() + " " + c.getTree().getName());
        }
        System.exit(0);
    }
}
