"""Which classes are the JDK's own."""

#: The packages of the JDK's own classes.
JDK = ("java.", "javax.", "jdk.", "sun.", "com.sun.")


def is_jdk_class(name: str) -> bool:
    """Whether a class is one of the JDK's own, or one that the JVM makes for a lambda."""
    return name.startswith(JDK) or "$$Lambda" in name
