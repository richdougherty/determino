package examples.env;

import java.io.File;
import nz.rd.determino.Guest;

/** A program that reads its configuration from system properties and the environment. */
public final class Config {
    private Config() {}

    public static String show() {
        String before = System.getProperty("app.mode", "default");
        System.setProperty("app.mode", "changed");
        return before + " " + System.getProperty("app.mode") + " " + System.getenv("REGION") + " " + System.getenv().size()
                + " " + System.getProperty("user.dir") + " " + new File("data").getAbsolutePath() + " " + Integer.getInteger("app.port", 1)
                + " " + Boolean.getBoolean("app.debug") + " " + System.getProperty("user.name") + " " + System.getProperty("os.name");
    }

    /** A node: reports its id, and whether a property set by the other node shows through. */
    public static void node() {
        String seen = System.getProperty("leak");
        System.setProperty("leak", Guest.node());
        Guest.send("harness", Guest.node() + " id=" + System.getProperty("node.id") + " env=" + System.getenv("ROLE") + " leak=" + seen);
    }
}
