import javax.print.PrintServiceLookup;
import javax.sound.midi.MidiSystem;
import javax.sound.sampled.AudioSystem;

/** A machine without printers and without sound, except what Java itself plays. */
public class NoDevices {
    public static void main(String[] args) throws Exception {
        System.out.println(PrintServiceLookup.lookupPrintServices(null, null).length + " printers, " + PrintServiceLookup.lookupDefaultPrintService());
        System.out.println(AudioSystem.getMixerInfo().length + " mixers");
        for (var device : MidiSystem.getMidiDeviceInfo()) {
            System.out.println(device);
        }
        try {
            AudioSystem.getClip();
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
        }
    }
}
