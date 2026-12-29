package io.mankea.eth.tailz

import io.mankea.eth.tailz.abi.*
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.{DefaultBlockParameter, Response}
import org.web3j.protocol.core.methods.request.EthFilter
import org.web3j.protocol.core.methods.response.EthLog
import org.web3j.protocol.http.HttpService
import zio.*

import scala.jdk.CollectionConverters.*

final case class RpcException(code: Int, message: String) extends RuntimeException(s"RPC error $code: $message")

/** The node calls that tailing needs. Implement it to use another transport or to test without a node. */
trait EthClient {
  def chainId: Task[BigInt]
  def currentBlock: Task[BigInt]

  /** Logs of a contract in the given block range. Both ends are inclusive. */
  def logs(contractAddress: String, from: BigInt, to: BigInt): Task[Chunk[RawLog]]
}

object EthClient {

  def live(rpcUrl: String): ZLayer[Any, Throwable, EthClient] =
    ZLayer.scoped {
      ZIO
        .acquireRelease(ZIO.attempt(Web3j.build(new HttpService(rpcUrl))))(web3j => ZIO.succeed(web3j.shutdown()))
        .map(Web3jClient(_))
    }

  private final class Web3jClient(web3j: Web3j) extends EthClient {

    def chainId: Task[BigInt] =
      ZIO.attemptBlocking(checked(web3j.ethChainId.send()).getChainId).map(BigInt(_))

    def currentBlock: Task[BigInt] =
      ZIO.attemptBlocking(checked(web3j.ethBlockNumber.send()).getBlockNumber).map(BigInt(_))

    def logs(contractAddress: String, from: BigInt, to: BigInt): Task[Chunk[RawLog]] = {
      val filter = new EthFilter(block(from), block(to), contractAddress)
      ZIO.attemptBlocking {
        Chunk.fromIterable(checked(web3j.ethGetLogs(filter).send()).getLogs.asScala).map {
          case l: EthLog.LogObject => toRawLog(l)
          case other => throw new IllegalStateException(s"Expected a log object but got $other")
        }
      }
    }

    private def block(number: BigInt) = DefaultBlockParameter.valueOf(number.bigInteger)

    // web3j reports RPC errors in the response, with a null result, and does not throw
    private def checked[R <: Response[?]](response: R): R =
      if (response.hasError) throw RpcException(response.getError.getCode, response.getError.getMessage) else response

    private def toRawLog(l: EthLog.LogObject) = RawLog(
      address = Address(l.getAddress),
      topics = l.getTopics.asScala.toList.map(HexBytes(_)),
      data = HexBytes(l.getData),
      blockNumber = BigInt(l.getBlockNumber),
      transactionHash = l.getTransactionHash,
      logIndex = l.getLogIndex.longValueExact
    )
  }
}
