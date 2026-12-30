package litmus

/** The parameter is used by a method. */
final class WithDef(name: String) { def text: String = "hello " + name }

/** The parameter is used by a lazy val only. */
final class WithLazyVal(name: String) { lazy val text: String = "hello " + name }

/** The field's value is computed in the constructor. */
final class ComputedDef(first: String) { private[this] val name = first.concat("!"); def text: String = "hello " + name }
final class ComputedLazyVal(first: String) { private[this] val name = first.concat("!"); lazy val text: String = "hello " + name }

/** A by-name parameter. */
final class ByName(name: => String) { lazy val text: String = name }
