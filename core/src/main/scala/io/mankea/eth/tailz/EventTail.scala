package io.mankea.eth.tailz

import zio.*
import zio.stream.*

/** @param follow
  *   keep waiting for new blocks once the current one is reached, instead of ending the stream
  * @param chunkSize
  *   number of blocks to request at once
  * @param retry
  *   applied to every failed node call. The stream fails once it is exhausted, so that no block range is ever skipped.
  */
final case class TailConfig(
    contractAddress: String,
    fromBlock: BigInt,
    follow: Boolean = false,
    pollingInterval: Duration = 12.seconds,
    chunkSize: Int = 10000,
    retry: Schedule[Any, Throwable, Any] = TailConfig.defaultRetry
)

object TailConfig {

  /** 8 retries over about 4 minutes */
  val defaultRetry: Schedule[Any, Throwable, Any] = Schedule.exponential(1.second) && Schedule.recurs(8)
}

enum Progress {
  case Fetched(from: BigInt, to: BigInt, logs: Int)
  case CaughtUp(currentBlock: BigInt, pollingInterval: Duration)
  case CallFailed(description: String, error: Throwable)
}

object EventTail {

  /** Logs what is happening through ZIO's logger. */
  val logProgress: Progress => UIO[Unit] = {
    case Progress.Fetched(from, to, logs) => ZIO.logDebug(s"Fetched $logs logs from blocks $from to $to")
    case Progress.CaughtUp(block, _) => ZIO.logDebug(s"Caught up at block $block")
    case Progress.CallFailed(description, e) => ZIO.logWarning(s"Failed $description: ${e.getMessage}")
  }

  /** The typed events of a contract. Logs that aren't in its ABI are left out. Malformed ones are left out with a warning. */
  def events[E](
      contract: ContractEvents[E],
      config: TailConfig,
      onProgress: Progress => UIO[Unit] = logProgress
  ): ZStream[EthClient, Throwable, EventLog[E]] =
    decoded(contract, config, onProgress).mapZIO { log =>
      log.event match {
        case Right(event) => ZIO.some(log.copy(event = event))
        case Left(DecodeError.UnknownEvent(_)) => ZIO.none
        case Left(DecodeError.MalformedEvent(name, reason)) =>
          ZIO.logWarning(s"Skipping malformed $name in ${log.transactionHash}, log ${log.logIndex}: $reason").as(None)
      }
    }.collectSome

  /** Every log of a contract, including those that could not be decoded. */
  def decoded[E](
      contract: ContractEvents[E],
      config: TailConfig,
      onProgress: Progress => UIO[Unit] = logProgress
  ): ZStream[EthClient, Throwable, EventLog[Either[DecodeError, E]]] =
    raw(config, onProgress).map(l => EventLog(l.blockNumber, l.transactionHash, l.logIndex, l.address, contract.decode(l)))

  def raw(config: TailConfig, onProgress: Progress => UIO[Unit] = logProgress): ZStream[EthClient, Throwable, RawLog] = {

    def call[A](description: String)(task: Task[A]): Task[A] =
      task.tapError(e => onProgress(Progress.CallFailed(description, e))).retry(config.retry)

    def fetch(client: EthClient, from: BigInt): Task[Option[(Chunk[RawLog], BigInt)]] =
      call("getting the current block")(client.currentBlock).flatMap { current =>
        if (from <= current) {
          val to = current.min(from + config.chunkSize - 1)
          for {
            logs <- call(s"getting blocks $from to $to")(client.logs(config.contractAddress, from, to))
            _ <- onProgress(Progress.Fetched(from, to, logs.size))
          } yield Some((logs, to + 1))
        } else if (config.follow)
          onProgress(Progress.CaughtUp(current, config.pollingInterval)) *> ZIO.sleep(config.pollingInterval).as(Some((Chunk.empty, from)))
        else ZIO.none
      }

    if (config.chunkSize < 1) ZStream.fail(new IllegalArgumentException(s"chunkSize must be positive but was ${config.chunkSize}"))
    else ZStream.serviceWithStream[EthClient](client => ZStream.unfoldChunkZIO(config.fromBlock)(fetch(client, _)))
  }
}
