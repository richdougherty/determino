import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.server.*;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.*;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.client.*;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

/** An SSH server and client in one process: a password, a command, files over SFTP. */
public class Sshd {
    public static void main(String[] a) throws Exception {
        java.nio.file.Path d = Files.createTempDirectory("ssh");
        SshServer s = SshServer.setUpDefaultServer();
        s.setHost("127.0.0.1"); s.setPort(0); s.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
        s.setPasswordAuthenticator((u, p, x) -> u.equals("ann") && p.equals("secret"));
        s.setCommandFactory((ch, line) -> new Command() {
            OutputStream o; ExitCallback e;
            @Override public void setInputStream(InputStream i) { } @Override public void setOutputStream(OutputStream x) { o = x; } @Override public void setErrorStream(OutputStream x) { } @Override public void setExitCallback(ExitCallback x) { e = x; }
            @Override public void start(ChannelSession c, Environment v) throws IOException { o.write(("ran " + line + " for " + v.getEnv().get("USER") + "\n").getBytes()); o.flush(); e.onExit(0); }
            @Override public void destroy(ChannelSession c) { }
        });
        s.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        s.start();
        try (SshClient c = SshClient.setUpDefaultClient()) {
            c.setServerKeyVerifier((x, y, z) -> true);
            c.start();
            try (var x = c.connect("ann", "127.0.0.1", s.getPort()).verify(Duration.ofSeconds(30)).getSession()) {
                x.addPasswordIdentity("secret"); x.auth().verify(Duration.ofSeconds(30));
                System.out.print(x.executeRemoteCommand("list all"));
                try (SftpClient f = SftpClientFactory.instance().createSftpClient(x)) {
                    String p = d.resolve("t.txt").toString().replace('\\', '/');
                    try (OutputStream o = f.write(p)) { o.write(new byte[100_000]); }
                    System.out.println(f.stat(p).getSize() + " " + Files.size(d.resolve("t.txt")));
                    f.rename(p, p + "2"); System.out.println(Files.exists(d.resolve("t.txt2")));
                }
            }
            try (var x = c.connect("ann", "127.0.0.1", s.getPort()).verify(Duration.ofSeconds(30)).getSession()) { x.addPasswordIdentity("wrong"); x.auth().verify(Duration.ofSeconds(30)); } catch (Exception e) { System.out.println(e.getClass().getSimpleName()); }
        }
        s.stop();
        System.exit(0);
    }
}
