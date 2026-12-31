import org.python.util.PythonInterpreter;

public class Jython {
    public static void main(String[] a) {
        System.setProperty("python.import.site", "false");
        System.setProperty("python.cachedir.skip", "true");
        try (PythonInterpreter p = new PythonInterpreter()) {
            p.exec("def f(n):\n  return n if n < 2 else f(n - 1) + f(n - 2)\nprint [f(i) for i in range(12)]");
            p.exec("from java.util import ArrayList\nl = ArrayList()\nl.add(3); l.add(1)\nprint sorted(l), 2 ** 70, '%05.2f' % 3.14159");
            p.exec("class A(object):\n  def __repr__(self): return 'an A'\nprint A()");
            p.exec("try:\n  1 / 0\nexcept ZeroDivisionError as e:\n  print e");
            System.out.println(p.eval("{'a': 1}['a'] + 1"));
        }
    }
}
