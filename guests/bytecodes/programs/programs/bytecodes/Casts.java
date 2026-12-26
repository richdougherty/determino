package programs.bytecodes;

/**
 * checkcast and instanceof (JVMS 6.5, both with the same rules for what is of a type: a class and those above it, an
 * interface and those it extends, and for arrays the element's type by the same rules, or Object, Cloneable and
 * java.io.Serializable). A null passes any checkcast and is an instance of nothing.
 */
public final class Casts {
    interface Named {}
    interface Loud extends Named {}
    static class Animal {}
    static class Dog extends Animal implements Loud {}
    static class Puppy extends Dog {}
    static class Cat extends Animal {}

    static String is(boolean b) { return b ? "t" : "f"; }

    public static String instanceOfClasses() {
        Object dog = new Dog(), puppy = new Puppy(), cat = new Cat(), animal = new Animal();
        return is(dog instanceof Animal) + is(dog instanceof Dog) + is(dog instanceof Puppy) + is(dog instanceof Cat) + " " + is(puppy instanceof Dog) + is(puppy instanceof Animal)
                + is(cat instanceof Dog) + is(animal instanceof Dog) + is(animal instanceof Object);
    }

    public static String instanceOfInterfaces() {
        Object dog = new Dog(), puppy = new Puppy(), cat = new Cat();
        return is(dog instanceof Loud) + is(dog instanceof Named) + is(puppy instanceof Loud) + is(puppy instanceof Named) + is(cat instanceof Named) + is(cat instanceof Loud);
    }

    public static String nullIsAnInstanceOfNothing() {
        Object nothing = null;
        return is(nothing instanceof Object) + is(nothing instanceof Dog) + is(nothing instanceof Named) + is(nothing instanceof int[]);
    }

    public static String instanceOfArrays() {
        Object ints = new int[1], dogs = new Dog[1], grid = new int[1][1], animals = new Animal[1], longs = new long[1];
        return is(ints instanceof int[]) + is(ints instanceof Object) + is(ints instanceof long[]) + is(longs instanceof int[]) + is(ints instanceof Object[]) + " "
                + is(dogs instanceof Dog[]) + is(dogs instanceof Animal[]) + is(dogs instanceof Object[]) + is(dogs instanceof Named[]) + is(dogs instanceof Puppy[])
                + is(animals instanceof Dog[]) + is(dogs instanceof Cat[]) + " " + is(grid instanceof int[][]) + is(grid instanceof Object[]) + is(grid instanceof int[])
                + is(grid instanceof Object[][]) + is(grid instanceof long[][]);
    }

    public static String arraysAreCloneableAndSerializable() {
        Object ints = new int[1], dogs = new Dog[1], grid = new int[1][1], dog = new Dog();
        return is(ints instanceof Cloneable) + is(ints instanceof java.io.Serializable) + is(dogs instanceof Cloneable) + is(grid instanceof Cloneable[])
                + is(grid instanceof java.io.Serializable[]) + is(dog instanceof Cloneable) + is(dogs instanceof Cloneable[]);
    }

    static String toDog(Object o) {
        try {
            Dog d = (Dog) o;
            return d == null ? "null" : "dog";
        } catch (ClassCastException e) {
            return "no";
        }
    }

    static String toNamed(Object o) {
        try {
            Named n = (Named) o;
            return n == null ? "null" : "named";
        } catch (ClassCastException e) {
            return "no";
        }
    }

    public static String castsToClassesAndInterfaces() {
        return toDog(new Dog()) + "," + toDog(new Puppy()) + "," + toDog(new Animal()) + "," + toDog(new Cat()) + "," + toDog(null) + "," + toDog(new Dog[1]) + ";"
                + toNamed(new Dog()) + "," + toNamed(new Cat()) + "," + toNamed(null) + "," + toNamed(new Object());
    }

    static String toInts(Object o) {
        try {
            int[] a = (int[]) o;
            return a == null ? "null" : "ints";
        } catch (ClassCastException e) {
            return "no";
        }
    }

    static String toAnimals(Object o) {
        try {
            Animal[] a = (Animal[]) o;
            return a == null ? "null" : "animals";
        } catch (ClassCastException e) {
            return "no";
        }
    }

    static String toObjects(Object o) {
        try {
            Object[] a = (Object[]) o;
            return a == null ? "null" : "objects";
        } catch (ClassCastException e) {
            return "no";
        }
    }

    public static String castsToArrays() {
        return toInts(new int[1]) + "," + toInts(new long[1]) + "," + toInts(new int[1][1]) + "," + toInts(null) + "," + toInts(new Object()) + ";" + toAnimals(new Animal[1]) + ","
                + toAnimals(new Dog[1]) + "," + toAnimals(new Object[1]) + "," + toAnimals(new Animal[1][1]) + "," + toAnimals(new Dog()) + ";" + toObjects(new Dog[1]) + ","
                + toObjects(new int[1]) + "," + toObjects(new int[1][1]) + "," + toObjects(new Object());
    }

    public static String aFailedCastThrowsAndLeavesTheObject() {
        Object o = new Cat();
        try {
            Dog d = (Dog) o;
            return "cast";
        } catch (ClassCastException e) {
            return is(o instanceof Cat) + is(e instanceof RuntimeException);
        }
    }

    static <T> T unchecked(Object o) {
        @SuppressWarnings("unchecked")
        T t = (T) o;
        return t;
    }

    public static String genericsCastWhereTheyAreUsed() {
        // The method casts nothing; the caller's checkcast is where it fails.
        Object fine = Casts.<Object>unchecked(new Cat());
        try {
            Dog d = Casts.<Dog>unchecked(new Cat());
            return "cast";
        } catch (ClassCastException e) {
            return "failed at the caller, " + is(fine instanceof Cat);
        }
    }

    private Casts() {}
}
