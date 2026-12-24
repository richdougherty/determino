package examples.jdk;

import java.nio.file.attribute.FileTime;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** A JDK class outside {@code java.util.concurrent} whose methods take a {@link TimeUnit}. */
public final class TimesInUnits {
    private TimesInUnits() {}

    public static String run() {
        FileTime time = FileTime.from(90, TimeUnit.MINUTES);
        Function<TimeUnit, Long> in = time::to;
        return time + " " + time.to(TimeUnit.SECONDS) + " " + in.apply(TimeUnit.MICROSECONDS) + " "
                + time.equals(FileTime.fromMillis(TimeUnit.MINUTES.toMillis(90)));
    }
}
