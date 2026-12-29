// Shared with the sbt plugin, so this module has to compile with Scala 2.12 as well
package io.mankea.eth.tailz.abi

import java.io.IOException
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration

import scala.util.control.NonFatal

/** The events of a verified contract.
  *
  * @param entries
  *   JSON of each event, as it is in the ABIs
  * @param implementations
  *   names of the contracts behind a proxy whose events are included
  * @param unverified
  *   addresses of the contracts behind a proxy that aren't verified, so their events are missing
  */
final case class FetchedAbi(contractName: String, entries: List[ujson.Value], implementations: List[String], unverified: List[String]) {
  def events: List[AbiEvent] = entries.map(Abi.parseEvent)
}

/** Looks up ABIs on [[https://sourcify.dev Sourcify]], which publishes them for contracts with verified source code. */
object Sourcify {

  val DefaultServer = "https://sourcify.dev/server"

  private lazy val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

  /** Fetches the events of a contract. For a proxy that includes the events of its current implementations, such as the facets of a
    * diamond. Events that only older implementations emitted are not included.
    *
    * Blocks, and throws an [[AbiException]] when the contract is not verified or the server can't be reached.
    */
  def fetch(chainId: BigInt, address: String, server: String = DefaultServer): FetchedAbi = {
    if (!address.matches("0x[0-9a-fA-F]{40}")) throw AbiException(s"'$address' is not a contract address")

    def contract(address: String, fields: String): Option[ujson.Value] =
      get(s"${server.stripSuffix("/")}/v2/contract/$chainId/${address.toLowerCase}?fields=$fields")

    val main = contract(address, "abi,compilation,proxyResolution").getOrElse {
      throw AbiException(s"contract $address is not verified on Sourcify for chain $chainId")
    }
    val implementations = for {
      resolution <- field(main, "proxyResolution").toList
      if field(resolution, "isProxy").flatMap(_.boolOpt).contains(true)
      implementation <- field(resolution, "implementations").flatMap(_.arrOpt).map(_.toList).getOrElse(Nil)
      implementationAddress <- field(implementation, "address").flatMap(_.strOpt)
    } yield implementationAddress -> contract(implementationAddress, "abi,compilation")

    val verified = implementations.collect { case (_, Some(json)) => json }
    FetchedAbi(
      contractName = name(main).getOrElse(address),
      entries = Abi.mergeEntries((main :: verified).flatMap(events)).value.toList,
      implementations = verified.flatMap(name),
      unverified = implementations.collect { case (implementationAddress, None) => implementationAddress }
    )
  }

  private def events(contract: ujson.Value): List[ujson.Value] = field(contract, "abi").map(Abi.eventEntries).getOrElse(Nil)

  private def name(contract: ujson.Value): Option[String] = field(contract, "compilation").flatMap(field(_, "name")).flatMap(_.strOpt)

  private def field(json: ujson.Value, key: String): Option[ujson.Value] = json.objOpt.flatMap(_.get(key)).filterNot(_.isNull)

  /** Empty when the server doesn't know the contract. */
  private def get(url: String): Option[ujson.Value] = {
    val request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("User-Agent", "eth-tailz").GET().build()
    val response =
      try client.send(request, HttpResponse.BodyHandlers.ofString())
      catch { case e: IOException => throw AbiException(s"could not reach $url: ${Option(e.getMessage).getOrElse(e.toString)}") }
    response.statusCode match {
      case 200 =>
        try Some(ujson.read(response.body))
        catch { case NonFatal(e) => throw AbiException(s"$url did not answer with JSON: ${e.getMessage}") }
      case 404 => None
      case status => throw AbiException(s"$url answered with HTTP $status")
    }
  }
}
