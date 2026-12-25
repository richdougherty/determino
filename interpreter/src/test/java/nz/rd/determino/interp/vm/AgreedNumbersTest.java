package nz.rd.determino.interp.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** The numbers of the system whose JDK is stepped (fcntl.h, errno.h, sys/socket.h). With Linux's written in, a file could not be created on a Mac. */
class AgreedNumbersTest {
    private static final AgreedNumbers NUMBERS = new AgreedNumbers();

    private static void are(int create, int exclusive, int truncate, int append, int notEmpty, String reuse, String linger, String receive) {
        assertEquals(create + " " + exclusive + " " + truncate + " " + append + " " + notEmpty, NUMBERS.file("O_CREAT") + " " + NUMBERS.file("O_EXCL") + " "
                + NUMBERS.file("O_TRUNC") + " " + NUMBERS.file("O_APPEND") + " " + NUMBERS.file("ENOTEMPTY"));
        assertEquals(reuse + " " + linger + " " + receive, NUMBERS.socket("SO_REUSEADDR") + " " + NUMBERS.socket("SO_LINGER") + " " + NUMBERS.socket("SO_RCVBUF"));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void onLinux() {
        are(0100, 0200, 01000, 02000, 39, "1/2", "1/13", "1/8");
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void onAMac() {
        are(0x200, 0x800, 0x400, 8, 66, "65535/4", "65535/128", "65535/4098");
    }
}
