import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;

/** A program that looks for JVMs, and asks for agents that can't be. */
public class Attaches {
    static void load(String to, String jar, String options) {
        try {
            VirtualMachine v = VirtualMachine.attach(to);
            try {
                v.loadAgent(jar, options);
                System.out.println("it has it");
            } finally {
                v.detach();
            }
        } catch (Throwable t) {
            System.out.println(t);
        }
        System.out.flush();
    }

    public static void main(String[] args) {
        String me = "" + ProcessHandle.current().pid();
        for (VirtualMachineDescriptor d : VirtualMachine.list()) {
            System.out.println(d.displayName() + " " + d.id().equals(me) + " " + d.provider().name());
        }
        load("999999", args[0], null);
        load("abc", args[0], null);
        load(me, "absent.jar", null);
        load(me, args[1], null);
        load(me, args[0], null);
        load(me, args[0], "again");
    }
}
