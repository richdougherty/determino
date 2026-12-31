import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReader;
import java.lang.module.ModuleReference;
import java.util.Optional;
import java.util.Set;

/// A layer can't have a package from which the class path's loader has a class already.
public class LayerOver {
    static void layer(String name, String of) {
        var module = ModuleDescriptor.newModule(name).requires("java.base").packages(Set.of(of)).build();
        var it = new ModuleReference(module, null) {
            public ModuleReader open() { throw new UnsupportedOperationException(); }
        };
        var finder = new ModuleFinder() {
            public Optional<ModuleReference> find(String n) { return n.equals(name) ? Optional.of(it) : Optional.empty(); }
            public Set<ModuleReference> findAll() { return Set.of(it); }
        };
        Configuration c = ModuleLayer.boot().configuration().resolve(finder, ModuleFinder.of(), Set.of(name));
        try {
            System.out.println(ModuleLayer.boot().defineModules(c, n -> LayerOver.class.getClassLoader()));
        } catch (LayerInstantiationException e) {
            System.out.println(e.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        layer("first", "unused");
        Class.forName(args[0]);
        layer("second", args[0].substring(0, args[0].lastIndexOf('.')));
    }
}
