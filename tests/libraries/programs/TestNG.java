import java.util.*;
import java.util.concurrent.*;
import org.testng.*;
import org.testng.annotations.*;

public class TestNG {
    public static class T {
        static final Set<String> SEEN = new ConcurrentSkipListSet<>();
        @DataProvider(parallel = true) public Object[][] d() { return new Object[][] {{1}, {2}, {3}}; }
        @Test(dataProvider = "d", groups = "g") public void one(int i) { SEEN.add("one" + i); Assert.assertTrue(i < 3); }
        @Test(dependsOnGroups = "g") public void two() { SEEN.add("two"); }
        @Test(invocationCount = 4, threadPoolSize = 2) public void many() { SEEN.add("many"); }
        @Test(expectedExceptions = IllegalStateException.class) public void thrown() { throw new IllegalStateException(); }
    }

    public static void main(String[] a) throws Exception {
        org.testng.TestNG t = new org.testng.TestNG(false);
        t.setOutputDirectory(java.nio.file.Files.createTempDirectory("testng").toString());
        t.setTestClasses(new Class<?>[] {T.class});
        t.setVerbose(0);
        TestListenerAdapter l = new TestListenerAdapter();
        t.addListener(l);
        t.run();
        System.out.println(l.getPassedTests().size() + " " + l.getFailedTests().size() + " " + l.getSkippedTests().size() + " " + T.SEEN);
        System.exit(0);
    }
}
