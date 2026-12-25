package probe;
// A probe from determino 0.4's own tests, without its main.
import java.util.*; import java.util.concurrent.*; import java.util.concurrent.atomic.*; import java.util.function.*;
public class MethodRefs {
  static class M extends ConcurrentHashMap<String,Object> {} static class Q extends ConcurrentLinkedQueue<Object> {} static class Ref extends AtomicReference<Object> {} static class L extends CopyOnWriteArrayList<Object> {}
  static int[] mk(){ int[] x=new int[1]; x[0]=1; return x; }
  static String two(Consumer<Object> put, Supplier<Object> get) throws Exception { String[] s={"none"}; Thread a=new Thread(()->put.accept(mk())), b=new Thread(()->{ Object o=get.get(); if(o!=null) s[0]=""+((int[])o)[0]; }); a.start(); b.start(); a.join(); b.join(); return s[0]; }
  static String sb(Consumer<Object> p1, Supplier<Object> g1, Consumer<Object> p2, Supplier<Object> g2) throws Exception { Object[] r=new Object[2]; Thread a=new Thread(()->{p1.accept("x"); r[0]=g2.get();}), b=new Thread(()->{p2.accept("x"); r[1]=g1.get();}); a.start(); b.start(); a.join(); b.join(); return (r[0]==null?0:1)+""+(r[1]==null?0:1); }
  static class Mk { M m; Mk(M m){this.m=m;} }
  public static String mapRef() throws Exception { M m=new M(); BiFunction<String,Object,Object> p=m::put; Function<String,Object> g=m::get; return two(o->p.apply("k",o), ()->g.apply("k")); }
  public static String mapCall() throws Exception { M m=new M(); return two(o->m.put("k",o), ()->m.get("k")); }
  public static String queueRef() throws Exception { Q q=new Q(); return two(q::add, q::poll); }
  public static String queueCall() throws Exception { Q q=new Q(); return two(o->q.add(o), ()->q.poll()); }
  public static String atomicRef() throws Exception { Ref q=new Ref(); return two(q::set, q::get); }
  public static String atomicCall() throws Exception { Ref q=new Ref(); return two(o->q.set(o), ()->q.get()); }
  public static String unboundRef() throws Exception { Ref q=new Ref(); BiConsumer<Ref,Object> s=Ref::set; Function<Ref,Object> g=Ref::get; return two(o->s.accept(q,o), ()->g.apply(q)); }
  public static String listRef() throws Exception { L q=new L(); return two(q::add, ()->q.isEmpty()?null:q.get(0)); }
  public static String sbRef() throws Exception { Ref x=new Ref(), y=new Ref(); return sb(x::set,x::get,y::set,y::get); }
  public static String sbCall() throws Exception { Ref x=new Ref(), y=new Ref(); return sb(o->x.set(o),()->x.get(),o->y.set(o),()->y.get()); }
}
