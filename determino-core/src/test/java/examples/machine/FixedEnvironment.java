package examples.machine;
public class FixedEnvironment {
    public static void main(String[] a) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String k : new String[] {"user.home", "user.dir", "user.name", "os.name", "os.arch", "os.version", "user.timezone", "file.encoding", "java.io.tmpdir", "line.separator", "path.separator", "java.version"}) sb.append(k).append('=').append(System.getProperty(k)).append(" | ");
        sb.append("procs=").append(Runtime.getRuntime().availableProcessors()).append(" zone=").append(java.util.TimeZone.getDefault().getID()).append(" locale=").append(java.util.Locale.getDefault()).append(" lang=").append(System.getProperty("user.language"));
        sb.append(" env(HOME)=" + System.getenv("HOME")).append(" env(PATH)=" + System.getenv("PATH")).append(" envSize=").append(System.getenv().size());
        sb.append(" hostName=").append(java.net.InetAddress.getLocalHost().getHostName()).append(" loopback=").append(java.net.InetAddress.getLoopbackAddress());
        sb.append(" cwd=").append(new java.io.File(".").getCanonicalPath()).append(" tmpExists=").append(new java.io.File(System.getProperty("java.io.tmpdir")).isDirectory());
        sb.append(" tz=").append(java.time.ZoneId.systemDefault()).append(" now=").append(java.time.LocalDate.now());
        System.out.println(sb);
    }
}
