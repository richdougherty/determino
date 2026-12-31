import javassist.*;
import javassist.util.proxy.*;

public class JavassistMakes {
    public static class Base { public String say(String s) { return "base " + s; } }

    public static void main(String[] a) throws Exception {
        ClassPool p = new ClassPool(true);
        p.insertClassPath(new ClassClassPath(JavassistMakes.class));
        CtClass c = p.makeClass("Made");
        c.addField(CtField.make("private int n = 3;", c));
        c.addMethod(CtMethod.make("public int sum(int k) { int s = n; for (int i = 0; i < k; i++) s += i; return s; }", c));
        c.addInterface(p.get("java.lang.Runnable"));
        c.addMethod(CtMethod.make("public void run() { System.out.println(\"ran \" + sum(5)); }", c));
        ((Runnable) c.toClass(JavassistMakes.class).getDeclaredConstructor().newInstance()).run();
        ProxyFactory f = new ProxyFactory();
        f.setSuperclass(Base.class);
        Base b = (Base) f.create(new Class<?>[0], new Object[0], (self, m, next, args) -> "[" + next.invoke(self, args) + "]");
        System.out.println(b.say("x"));
        CtClass d = p.get("JavassistMakes$Base");
        System.out.println(d.getDeclaredMethod("say").getMethodInfo().getCodeAttribute().getMaxLocals() + " " + d.getDeclaredMethod("say").getSignature());
    }
}
