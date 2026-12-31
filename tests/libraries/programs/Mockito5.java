import static org.mockito.Mockito.*;
import java.util.*;

/** The maker of mocks that Mockito 5 takes by default: it changes classes that are loaded, by an agent of its own. Final classes and static methods too. */
public class Mockito5 {
    static final class Last { String name() { return "real"; } static int count() { return 1; } }
    public static void main(String[] a) {
        Last l = mock(Last.class);
        when(l.name()).thenReturn("played", "again");
        System.out.println(l.name() + " " + l.name() + " " + new Last().name());
        verify(l, times(2)).name();
        try (var s = mockStatic(Last.class)) { s.when(Last::count).thenReturn(7); System.out.println(Last.count()); }
        System.out.println(Last.count());
        List<String> spied = spy(new ArrayList<>(List.of("x")));
        doReturn(9).when(spied).size();
        System.out.println(spied.size() + " " + spied.get(0));
    }
}
