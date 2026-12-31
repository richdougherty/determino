import kotlinx.coroutines.*
import kotlinx.coroutines.channels.*
import kotlinx.coroutines.flow.*
fun main() = runBlocking {
    val a = async(Dispatchers.Default) { delay(20); 40 }
    val b = async { 2 }
    println(a.await() + b.await())
    val c = Channel<Int>(2)
    launch { for (i in 1..5) c.send(i); c.close() }
    var s = 0; for (i in c) s += i; println(s)
    println(flow { for (i in 1..4) emit(i) }.map { it * it }.toList())
    println(withTimeoutOrNull(20) { delay(10_000); 1 })
}
