package probe;
// A probe from determino 0.4's own tests, without its main.
import java.util.*; import java.util.concurrent.*; import java.util.concurrent.atomic.*; import java.util.function.*;
public class Callbacks {
  static String two(Runnable w, Supplier<Object> r) throws Exception { String[] s={"none"}; Thread a=new Thread(w), b=new Thread(()->{ Object o=r.get(); if(o!=null) s[0]=""+val(o); }); a.start(); b.start(); a.join(); b.join(); return s[0]; }
  static int val(Object o){ return o instanceof int[] x ? x[0] : ((Box)o).v; }
  static class Box { int v; Box(){ v=1; } }
  static int[] mk(){ int[] x=new int[1]; x[0]=1; return x; }
  public static String computeIfAbsent() throws Exception { var m=new ConcurrentHashMap<String,Object>(); return two(()->m.computeIfAbsent("k",k->mk()), ()->m.get("k")); }
  public static String compute() throws Exception { var m=new ConcurrentHashMap<String,Object>(); return two(()->m.compute("k",(k,v)->new Box()), ()->m.get("k")); }
  public static String merge() throws Exception { var m=new ConcurrentHashMap<String,Object>(); m.put("k",new Box()); return two(()->m.merge("k","x",(k,v)->mk()), ()->m.get("k")); }
  public static String skip() throws Exception { var m=new ConcurrentSkipListMap<String,Object>(); return two(()->m.computeIfAbsent("k",k->mk()), ()->m.get("k")); }
  public static String updateAndGet() throws Exception { var m=new AtomicReference<Object>(); return two(()->m.updateAndGet(k->mk()), m::get); }
  public static String accumulate() throws Exception { var m=new AtomicReference<Object>(); return two(()->m.accumulateAndGet(null,(k,v)->mk()), m::get); }
  public static String arr() throws Exception { var m=new AtomicReferenceArray<Object>(1); return two(()->m.updateAndGet(0,k->mk()), ()->m.get(0)); }
  public static String future() throws Exception { var f=new CompletableFuture<Object>(); var g=f.thenApply(x->(Object)mk()); return two(()->f.complete("x"), ()->g.getNow(null)); }
  public static String task() throws Exception { var f=new FutureTask<Object>(Callbacks::mk); return two(f, ()->f.isDone()? f.resultNow():null); }
  public static String sync() throws Exception { var m=Collections.synchronizedMap(new HashMap<String,Object>()); return two(()->m.computeIfAbsent("k",k->mk()), ()->m.get("k")); }
  static class Mine extends AbstractList<Object> { public Object get(int i){ return mk(); } public int size(){ return 1; } }
  public static String cow() throws Exception { var l=new CopyOnWriteArrayList<Object>(); return two(()->l.addAll(new Mine()), ()->l.isEmpty()?null:l.get(0)); }
  public static String cowReplace() throws Exception { var l=new CopyOnWriteArrayList<Object>(List.of(new Box())); return two(()->l.replaceAll(x->mk()), ()->l.get(0)); }
  public static String queue() throws Exception { var l=new ConcurrentLinkedQueue<Object>(); return two(()->l.addAll(new Mine()), l::poll); }
}
