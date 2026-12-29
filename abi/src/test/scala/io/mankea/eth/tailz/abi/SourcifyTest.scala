package io.mankea.eth.tailz.abi

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.InetSocketAddress

class SourcifyTest extends munit.FunSuite {

  private def address(n: Int) = "0x" + "0" * 39 + n
  private def event(name: String) = s"""{"type":"event","name":"$name","inputs":[{"name":"a","type":"uint256","indexed":false}]}"""
  private def contract(name: String, abi: String, proxy: String = "null") =
    s"""{"abi":[$abi,{"type":"function","name":"f"}],"compilation":{"name":"$name"},"proxyResolution":$proxy}"""
  private def proxy(implementations: Int*) =
    s"""{"isProxy":true,"implementations":[${implementations.map(n => s"""{"address":"${address(n)}"}""").mkString(",")}]}"""

  private val contracts = Map(
    s"1/${address(1)}" -> contract("Proxy", event("Upgraded"), proxy(2, 3, 4)),
    s"1/${address(2)}" -> contract("FacetA", event("Upgraded") + "," + event("Paid")),
    s"1/${address(3)}" -> contract("FacetB", event("Paid") + "," + event("Closed")),
    s"1/${address(5)}" -> contract("Plain", event("Paid")),
    s"1/${address(6)}" -> "<html>"
  )

  private var requests = List.empty[String]

  private val server = new Fixture[String]("sourcify") {
    private var http: HttpServer = null
    def apply() = s"http://127.0.0.1:${http.getAddress.getPort}/"

    override def beforeAll(): Unit = {
      http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      http.createContext(
        "/",
        (exchange: HttpExchange) => {
          requests ::= exchange.getRequestURI.toString
          val body = contracts.get(exchange.getRequestURI.getPath.stripPrefix("/v2/contract/"))
          val bytes = body.getOrElse("{}").getBytes("UTF-8")
          exchange.sendResponseHeaders(if (body.isEmpty) 404 else 200, bytes.length.toLong)
          exchange.getResponseBody.write(bytes)
          exchange.close()
        }
      )
      http.start()
    }
    override def afterAll(): Unit = http.stop(0)
  }
  override def munitFixtures = List(server)

  test("a proxy gets the events of its verified implementations, each once") {
    val fetched = Sourcify.fetch(1, address(1), server())
    assertEquals(fetched.events.map(_.name), List("Upgraded", "Paid", "Closed"))
    assertEquals((fetched.contractName, fetched.implementations, fetched.unverified), ("Proxy", List("FacetA", "FacetB"), List(address(4))))
  }

  test("a plain contract gets its own events, whatever the case of the address") {
    val mixedCase = "0x" + "0" * 38 + "0A"
    assertEquals(Sourcify.fetch(1, address(5), server()).events.map(_.signature), List("Paid(uint256)"))
    intercept[AbiException](Sourcify.fetch(1, mixedCase, server()))
    assert(requests.head.contains(mixedCase.toLowerCase), requests.head)
  }

  test("unverified contracts, bad addresses and unusable answers are reported") {
    assert(intercept[AbiException](Sourcify.fetch(1, address(9), server())).message.contains("not verified"))
    assert(intercept[AbiException](Sourcify.fetch(2, address(5), server())).message.contains("chain 2"))
    intercept[AbiException](Sourcify.fetch(1, "0x12/../../x", server()))
    intercept[AbiException](Sourcify.fetch(1, address(6), server()))
    assert(intercept[AbiException](Sourcify.fetch(1, address(5), "http://127.0.0.1:9")).message.contains("could not reach"))
  }
}
