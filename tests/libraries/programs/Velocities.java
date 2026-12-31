import java.io.*;
import java.util.*;
import org.apache.velocity.VelocityContext;
import org.apache.velocity.app.VelocityEngine;

public class Velocities {
    public static void main(String[] a) {
        VelocityEngine e = new VelocityEngine();
        e.init();
        VelocityContext c = new VelocityContext();
        c.put("names", List.of("ann", "bob"));
        c.put("m", new TreeMap<>(Map.of("x", 1, "y", 2)));
        StringWriter w = new StringWriter();
        e.evaluate(c, w, "t", "#macro(b $t)<b>$t</b>#end#foreach($n in $names)#b($n)$foreach.count#if($foreach.hasNext), #end#end #set($s = $m.x + $m.y)$s $none ${m.x}$names.get(1).toUpperCase()");
        System.out.println(w);
        try { e.evaluate(c, w, "bad", "#if($x"); } catch (Exception x) { System.out.println(x.getClass().getSimpleName()); }
    }
}
