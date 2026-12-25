package probe;
// A probe from determino 0.4's own tests, without its main.
import lib.*; import java.util.function.*;
public class Lam { interface Mine extends Box {} static class K implements Mine { final Cell c=new Cell(); public Cell c(){ return c; } }
 static int[] mk(){ int[] x=new int[1]; x[0]=1; return x; }
 static String two(Runnable w, Supplier<Object> r) throws Exception { String[] s={"none"}; Thread a=new Thread(w), b=new Thread(()->{ Object o=r.get(); if(o!=null) s[0]=""+((int[])o)[0]; }); a.start(); b.start(); a.join(); b.join(); return s[0]; }
 public static String lambdaMine() throws Exception { var c=new Box.Cell(); Mine m=()->c; return two(()->m.put(mk()), ()->m.take()); }
 public static String lambdaBox() throws Exception { var c=new Box.Cell(); Box m=()->c; return two(()->m.put(mk()), ()->m.take()); }
 public static String classMine() throws Exception { Mine m=new K(); return two(()->m.put(mk()), ()->m.take()); }
 public static String anonMine() throws Exception { var c=new Box.Cell(); Mine m=new Mine(){ public Cell c(){ return c; } }; return two(()->m.put(mk()), ()->m.take()); }
 public static String refLambda() throws Exception { var c=new Box.Cell(); Mine m=()->c; Consumer<Object> p=m::put; Supplier<Object> t=m::take; return two(()->p.accept(mk()), t); }
}
