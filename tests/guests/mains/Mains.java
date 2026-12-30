// Each class is a program of its own, and begins in another way. For a JDK 25.

class Bare {
    void main() {
        System.out.println("an object's, without arguments");
    }
}

class Shared {
    static void main() {
        System.out.println("static, without arguments");
    }
}

class Told {
    void main(String[] args) {
        System.out.println("an object's, with " + args.length + " arguments");
    }
}

class Both {
    void main() {
        System.out.println("not this one");
    }

    static void main(String[] args) {
        System.out.println("the one with arguments first");
    }
}

class Inherits extends Bare {
}

interface Face {
    static void main() {
        System.out.println("an interface's");
    }
}

class Ordered {
    static {
        System.out.println("the class");
    }

    {
        System.out.println("the object");
    }

    void main() {
        System.out.println("main");
    }
}

class ThrowsInMain {
    void main() {
        throw new IllegalStateException("in main");
    }
}

class ThrowsBefore {
    ThrowsBefore() {
        throw new IllegalStateException("in the constructor");
    }

    void main() {
    }
}

class Hidden {
    private static void main(String[] args) {
    }
}

class Answers {
    int main() {
        return 1;
    }
}

class NeedsMore {
    NeedsMore(int n) {
    }

    void main() {
    }
}

class HiddenConstructor {
    private HiddenConstructor() {
    }

    void main() {
    }
}

abstract class Abstract {
    void main() {
    }
}

class Outer {
    class Inner {
        void main() {
        }
    }
}

class None {
}
