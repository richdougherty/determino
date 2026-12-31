import zio.*

/** Fibres: many at once, a race, a time limit, a queue, and what is run at the end. */
object Zio extends ZIOAppDefault:
  def run =
    for
      r <- Ref.make(0)
      _ <- ZIO.foreachParDiscard(1 to 1000)(i => r.update(_ + i))
      s <- r.get
      _ <- Console.printLine(s"sum $s")
      w <- (ZIO.sleep(5.seconds).as("slow")).race(ZIO.sleep(20.millis).as("fast"))
      _ <- Console.printLine(w)
      t <- ZIO.never.timeout(50.millis)
      _ <- Console.printLine(t)
      q <- Queue.bounded[Int](2)
      f <- ZIO.foreach(1 to 10)(q.offer).fork
      l <- ZIO.replicateZIO(10)(q.take)
      _ <- f.join
      _ <- Console.printLine(l.mkString(","))
      e <- ZIO.attempt(1 / 0).ensuring(Console.printLine("at the end").orDie).either
      _ <- Console.printLine(e.left.map(_.getMessage))
    yield ()
