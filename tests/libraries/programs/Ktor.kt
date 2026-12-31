import io.ktor.client.*
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*

/** A Ktor server and client, all in coroutines. */
fun main() {
    val s = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
        routing {
            get("/hello/{name}") { delay(20); call.respondText("hello " + call.parameters["name"]) }
            post("/up") { call.respondText(call.receiveText().uppercase()) }
        }
    }.start(wait = false)
    runBlocking {
        val port = s.resolvedConnectors().first().port
        val c = HttpClient(ClientCIO)
        println((1..4).map { async { c.get("http://127.0.0.1:$port/hello/$it").bodyAsText() } }.awaitAll())
        println(c.post("http://127.0.0.1:$port/up") { setBody("small") }.bodyAsText())
        println(c.get("http://127.0.0.1:$port/none").status)
        c.close()
    }
    s.stop(10, 100)
    System.exit(0)
}
