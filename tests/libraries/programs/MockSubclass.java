import static org.mockito.Mockito.*;
import java.util.*;
import java.util.concurrent.*;
import org.mockito.*;

/** Mockito 5 with mock-maker-subclass (a file in mockito-extensions names it): it makes subclasses and needs no agent,
    if a second file names member-accessor-reflection. */
public class MockSubclass {
    interface Store { String get(String key); void put(String key, String value) throws java.io.IOException; default int size() { return 3; } }
    static class Plain { protected int base = 5; int sum(int a) { return a + base; } String name() { return "real"; } }
    public static void main(String[] a) throws Exception {
        System.out.println(mockingDetails(mock(Store.class)).getMockCreationSettings().getMockMaker());
        Store s = mock(Store.class);
        when(s.get("a")).thenReturn("one", "two").thenThrow(new IllegalStateException("gone"));
        System.out.println(s.get("a") + " " + s.get("a") + " " + s.get("b") + " " + s.size());
        try { s.get("a"); } catch (IllegalStateException e) { System.out.println(e.getMessage()); }
        doThrow(new java.io.IOException("full")).when(s).put(eq("k"), anyString());
        try { s.put("k", "v"); } catch (java.io.IOException e) { System.out.println(e.getMessage()); }
        when(s.size()).thenCallRealMethod(); System.out.println(s.size());
        ArgumentCaptor<String> c = ArgumentCaptor.forClass(String.class);
        verify(s, times(3)).get("a"); verify(s).put(eq("k"), c.capture()); System.out.println(c.getValue());
        InOrder o = inOrder(s); o.verify(s).get("b"); o.verify(s).put("k", "v");
        try { verify(s, never()).get("b"); } catch (org.mockito.exceptions.base.MockitoAssertionError e) { System.out.println(e.getClass().getSimpleName()); }
        Plain p = spy(new Plain()); doReturn("played").when(p).name(); System.out.println(p.sum(2) + " " + p.name());
        List<String> l = spy(new ArrayList<>(List.of("x"))); doReturn(9).when(l).size(); System.out.println(l.size());
        // Its fields are copied by an agent, or by reflection, which java.base refuses: then the spy is empty.
        try { System.out.println(l.get(0)); } catch (IndexOutOfBoundsException e) { System.out.println("an empty spy"); }
        Plain q = mock(Plain.class, i -> i.getMethod().getName().equals("sum") ? 40 : null); System.out.println(q.sum(1) + " " + q.name());
        try (ExecutorService e = Executors.newFixedThreadPool(4)) { for (int i = 0; i < 8; i++) e.execute(() -> s.get("t")); }
        verify(s, timeout(1000).times(8)).get("t"); System.out.println("8 calls from 4 threads");
    }
}
