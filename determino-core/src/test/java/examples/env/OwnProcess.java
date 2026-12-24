package examples.env;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Locale;

/** What a program asks of its own process, and of the JDK's lists whose order is their JVM's. */
public final class OwnProcess {
    private OwnProcess() {}

    public static String process() {
        ProcessHandle self = ProcessHandle.current();
        return self.pid()
                + " " + (self.pid() == ManagementFactory.getRuntimeMXBean().getPid())
                + " " + self.isAlive()
                + " " + self.parent().isPresent()
                + " " + self.children().count()
                + " " + self.equals(ProcessHandle.current())
                + " " + self.info().command().isPresent();
    }

    /** Whether the JDK's locales and currencies come in the order of their names. */
    public static String lists() {
        List<String> locales = Arrays.stream(Locale.getAvailableLocales())
                .map(Locale::toLanguageTag)
                .toList();
        List<String> currencies = Currency.getAvailableCurrencies().stream()
                .map(Currency::getCurrencyCode)
                .toList();
        return (locales.size() > 1) + " " + locales.equals(locales.stream().sorted().toList())
                + " " + (currencies.size() > 1) + " " + currencies.equals(currencies.stream().sorted().toList());
    }
}
