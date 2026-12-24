package nz.rd.determino.internal.host;

import com.sun.tools.attach.VirtualMachine;

/** Run in a helper JVM by {@link HostAgent}: loads the agent jar into the JVM with the given pid. */
public final class HostAgentAttach {
    private HostAgentAttach() {}

    public static void main(String[] args) throws Exception {
        VirtualMachine vm = VirtualMachine.attach(args[0]);
        try {
            vm.loadAgent(args[1]);
        } finally {
            vm.detach();
        }
    }
}
