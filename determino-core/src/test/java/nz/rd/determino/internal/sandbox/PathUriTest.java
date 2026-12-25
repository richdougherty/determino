package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** {@code Path.toUri} in a run names the same file as the path. */
class PathUriTest {
    private static String uri(String path) throws Exception {
        return FilesRt.uri(new URI("file", null, path, null)).toString();
    }

    /** An e and its accent as two characters aren't composed to one: that would be another file. */
    @Test
    @Tag("reproducer")
    void eachCharacterOfTheNameIsEncodedAsItIs() throws Exception {
        assertEquals("file:///no%20such/e%CC%81%20100%25.txt", uri("/no such/e\u0301 100%.txt"));
        assertEquals("file:///%C3%A9%E6%BC%A2%F0%9F%98%80", uri("/\u00e9\u6f22\ud83d\ude00"));
        assertEquals("/e\u0301", URI.create(uri("/e\u0301")).getPath());
    }
}
