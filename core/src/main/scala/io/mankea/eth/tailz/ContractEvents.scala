package io.mankea.eth.tailz

import io.mankea.eth.tailz.abi.*
import org.web3j.crypto.Hash

import scala.util.control.NonFatal

/** A log as returned by the node. */
final case class RawLog(
    address: Address,
    topics: List[HexBytes],
    data: HexBytes,
    blockNumber: BigInt,
    transactionHash: String,
    logIndex: Long
)

/** A decoded event with its position on chain. */
final case class EventLog[+E](blockNumber: BigInt, transactionHash: String, logIndex: Long, address: Address, event: E)

enum DecodeError {

  /** The log's signature is not in the ABI. Anonymous events have no signature, so `topic` may be empty. */
  case UnknownEvent(topic: Option[HexBytes])

  /** The signature is in the ABI but the contents don't match it. */
  case MalformedEvent(name: String, reason: String)
}

/** Reads the parameters of one event. Indexed ones come from the topics, the rest from the data. */
final class LogReader private[tailz] (log: RawLog) {

  private val topics = log.topics.iterator.drop(1)
  private val reader = new AbiReader(Hex.decode(log.data), 0)

  def indexed[A](decoder: AbiDecoder[A]): A = new AbiReader(Hex.decode(topics.next()), 0).next(decoder)
  def data[A](decoder: AbiDecoder[A]): A = reader.next(decoder)
}

/** How to recognise and decode one event. `signature` is canonical, for example `Transfer(address,address,uint256)`. */
final class EventSpec[+E](val name: String, val signature: String, val indexedCount: Int)(read: LogReader => E) {

  val topic: HexBytes = HexBytes(Hash.sha3String(signature))

  private[tailz] def decode(log: RawLog): Either[DecodeError, E] =
    try Right(read(new LogReader(log)))
    catch { case NonFatal(e) => Left(DecodeError.MalformedEvent(name, Option(e.getMessage).getOrElse(e.toString))) }
}

/** The events of one contract. Normally generated from its ABI. */
final class ContractEvents[+E](val specs: List[EventSpec[E]]) {

  // The indexed count is part of the key because `indexed` is not part of the signature:
  // ERC-20 and ERC-721 `Transfer` share a topic and differ only in how many parameters are indexed.
  private val byTopic: Map[(String, Int), EventSpec[E]] = specs.map(s => (s.topic: String, s.indexedCount) -> s).toMap

  def decode(log: RawLog): Either[DecodeError, E] =
    log.topics.headOption
      .flatMap(topic => byTopic.get((topic, log.topics.size - 1)))
      .toRight(DecodeError.UnknownEvent(log.topics.headOption))
      .flatMap(_.decode(log))

  /** Decodes the events of both contracts. This one wins when both declare the same event. */
  def ++[E2](that: ContractEvents[E2]): ContractEvents[E | E2] =
    new ContractEvents[E | E2](that.specs ++ specs)
}
