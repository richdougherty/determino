package examples.files;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintStream;

/**
 * Streams made from a file descriptor: the standard three (a logging library's console appender writes to
 * {@code FileDescriptor.out}), and a second stream on an open file's descriptor, which carries on at the first's offset.
 */
public class Descriptors {
    public static void main(String[] args) throws Exception {
        PrintStream console = new PrintStream(new FileOutputStream(FileDescriptor.out), true);
        console.println("to the descriptor");
        console.close();
        System.out.println("out still valid: " + FileDescriptor.out.valid());
        System.out.println("in is empty: " + new FileInputStream(FileDescriptor.in).read());

        new File("/d").mkdirs();
        FileOutputStream first = new FileOutputStream("/d/f");
        first.write("abc".getBytes());
        FileOutputStream second = new FileOutputStream(first.getFD());
        second.write("def".getBytes());
        first.write('g');
        first.close();

        FileInputStream in = new FileInputStream("/d/f");
        in.read();
        FileInputStream rest = new FileInputStream(in.getFD());
        System.out.println("the rest: " + new String(rest.readAllBytes()));
        System.out.println("nothing left: " + in.read());
    }
}
