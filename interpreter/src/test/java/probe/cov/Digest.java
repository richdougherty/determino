package probe.cov;

import java.util.UUID;

/** A message digest, by way of a name-based UUID: needs the security providers. */
public class Digest {
    public static Object run() {
        return UUID.nameUUIDFromBytes("determino".getBytes()).toString();
    }
}
