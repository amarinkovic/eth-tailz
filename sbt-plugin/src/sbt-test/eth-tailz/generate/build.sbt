scalaVersion := "3.3.9"
enablePlugins(EthTailzPlugin)
ethTailzPackage := "example.contracts"
libraryDependencies += "io.mankea" %% "eth-tailz-cli" % sys.props("plugin.version")

// Stands in for sourcify.dev: a proxy with one verified and one unverified implementation
ethTailzSourcifyServer := "http://127.0.0.1:38997"

val startFakeSourcify = taskKey[Unit]("")
startFakeSourcify := {
  import com.sun.net.httpserver.{HttpExchange, HttpServer}
  def address(n: Int) = "0x" + "0" * 39 + n
  val contracts = Map(
    address(1) -> s"""{"abi":[],"compilation":{"name":"Proxy"},"proxyResolution":{"isProxy":true,"implementations":[{"address":"${address(2)}"},{"address":"${address(3)}"}]}}""",
    address(2) -> """{"abi":[{"type":"event","name":"Deposited","inputs":[{"name":"amount","type":"uint256","indexed":false}]}],"compilation":{"name":"Vault"}}"""
  )
  val server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 38997), 0)
  server.createContext(
    "/",
    (exchange: HttpExchange) => {
      val body = contracts.get(exchange.getRequestURI.getPath.split('/').last)
      val bytes = body.getOrElse("{}").getBytes("UTF-8")
      exchange.sendResponseHeaders(if (body.isEmpty) 404 else 200, bytes.length.toLong)
      exchange.getResponseBody.write(bytes)
      exchange.close()
    }
  )
  server.start()
}
