object ScalaHello:
  enum Color { case Red, Green }
  case class P(x: Int, y: String)
  def main(args: Array[String]): Unit =
    println((1 to 5).map(i => i * i).filter(_ % 2 == 1).mkString(","))
    println(P(1, "b").copy(x = 2).toString + " " + Color.values.toList + " " + Map("a" -> 1, "b" -> 2).foldLeft(0)(_ + _._2))
    lazy val l = { print("once "); 7 }
    println(l + l)
    println(BigInt(2).pow(70).toString + " " + LazyList.from(1).map(_ * 3).take(3).toList)
