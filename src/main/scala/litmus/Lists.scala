package litmus

import scala.collection.immutable.LinearSeq

/** Lists as the library makes them, and what a reader sees of one. */
object Lists {
  def lazyFrom(): AnyRef = LazyList.from(1)
  def lazyCons(): AnyRef = 1 #:: LazyList.empty[Int]
  def list(): AnyRef = 1 :: Nil
  def look(x: AnyRef): String =
    if (x == null) "none"
    else try { val l = x.asInstanceOf[LinearSeq[Any]]; if (l.isEmpty) "empty" else String.valueOf(l.head) } catch { case e: RuntimeException => e.getClass.getSimpleName }
}
