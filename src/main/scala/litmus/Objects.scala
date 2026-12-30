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

/** More parameters, so that the fields lie further from the object's header. */
final class ThreeLazyVal(a: String, b: String, c: String) { lazy val text: String = a + b + c }
final class ThreeDef(a: String, b: String, c: String) { def text: String = a + b + c }
final class NineLazyVal(a: String, b: String, c: String, d: String, e: String, f: String, g: String, h: String, i: String) { lazy val text: String = i + a + b + c + d + e + f + g + h }

/** With a fence at the end of the constructor. */
final class FencedLazyVal(name: String) { lazy val text: String = "hello " + name; scala.runtime.Statics.releaseFence() }
final class FencedNineLazyVal(a: String, b: String, c: String, d: String, e: String, f: String, g: String, h: String, i: String) { lazy val text: String = i + a + b + c + d + e + f + g + h; scala.runtime.Statics.releaseFence() }
