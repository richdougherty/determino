import jdk.jfr.*;

/** Uses the JDK's flight recorder, as libraries do that would write to it, on a JVM that has none. */
public class Recorder {
    static class Mine extends Event {
        int number;
    }

    interface Does {
        Object it() throws Exception;
    }

    static void say(String what, Does does) {
        try {
            System.out.println(what + ": " + does.it());
        } catch (Throwable e) {
            System.out.println(what + ": " + e);
        }
    }

    public static void main(String[] args) {
        say("available", FlightRecorder::isAvailable);
        say("initialized", FlightRecorder::isInitialized);
        say("an event", () -> {
            Mine e = new Mine();
            e.begin();
            e.number = 3;
            e.commit();
            return e.isEnabled() + " " + e.shouldCommit();
        });
        say("register", () -> {
            FlightRecorder.register(Mine.class);
            FlightRecorder.addPeriodicEvent(Mine.class, () -> System.out.println("never"));
            return "ok";
        });
        say("configurations", Configuration::getConfigurations);
        say("a configuration", () -> Configuration.getConfiguration("default"));
        say("type", () -> EventType.getEventType(Mine.class));
        say("recording", Recording::new);
        say("the recorder", FlightRecorder::getFlightRecorder);
    }
}
