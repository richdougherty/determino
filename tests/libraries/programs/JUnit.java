import org.junit.jupiter.api.*; import org.junit.platform.launcher.*; import org.junit.platform.launcher.core.*; import org.junit.platform.launcher.listeners.*; import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
public class JUnit {
    @TestMethodOrder(MethodOrderer.MethodName.class) public static class Some { @BeforeEach void b() { System.out.println("before"); } @Test void one() { Assertions.assertEquals(2, 1 + 1); } @Test void two() { Assertions.assertThrows(ArithmeticException.class, () -> System.out.println(1 / (int) 0L)); } @Test void three() { Assertions.fail("meant"); } @Disabled @Test void four() { } }
    public static void main(String[] a) {
        SummaryGeneratingListener l = new SummaryGeneratingListener(); LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request().selectors(selectClass(Some.class)).build(), l);
        TestExecutionSummary s = l.getSummary(); System.out.println(s.getTestsSucceededCount() + " " + s.getTestsFailedCount() + " " + s.getTestsSkippedCount() + " " + s.getFailures().get(0).getException().getMessage());
    }
}
