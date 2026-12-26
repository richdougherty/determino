/** Asks for the JDK's flight recorder, as libraries do that would write to it. */
public class Recorder {
    public static void main(String[] args) {
        System.out.println(jdk.jfr.FlightRecorder.isAvailable());
    }
}
