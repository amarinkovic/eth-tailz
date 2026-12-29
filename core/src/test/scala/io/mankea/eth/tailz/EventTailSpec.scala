package io.mankea.eth.tailz

import io.mankea.eth.tailz.abi.*
import zio.*
import zio.test.*

object EventTailSpec extends ZIOSpecDefault {

  private case class Ping(n: Int)
  private val ping = new EventSpec[Ping]("Ping", "Ping(uint8)", 0)(r => Ping(r.data(AbiDecoder.smallUint(8))))
  private val contract = new ContractEvents(List(ping))

  private def log(block: BigInt, topics: List[HexBytes] = List(ping.topic), data: String = "0x" + "0" * 63 + "1") =
    RawLog(Address("0x00"), topics, HexBytes(data), block, "0xabc", 0)

  /** One log per block. Records the ranges requested, and fails the first `failures` requests for logs. */
  private class FakeClient(head: Ref[BigInt], val ranges: Ref[List[(BigInt, BigInt)]], failures: Ref[Int], logAt: BigInt => RawLog) extends EthClient {
    def chainId = ZIO.succeed(BigInt(1))
    def currentBlock = head.get
    def logs(contractAddress: String, from: BigInt, to: BigInt) =
      failures.modify(n => (n > 0, n - 1)).flatMap {
        case true => ZIO.fail(RpcException(-32000, "busy"))
        case false => ranges.update(_ :+ (from, to)).as(Chunk.fromIterable((from to to).map(logAt)))
      }
  }

  private def fake(head: Ref[BigInt], failures: Int = 0, logAt: BigInt => RawLog = log(_)) =
    for {
      ranges <- Ref.make(List.empty[(BigInt, BigInt)])
      left <- Ref.make(failures)
    } yield new FakeClient(head, ranges, left, logAt)

  private val config = TailConfig("0x00", fromBlock = 1, chunkSize = 10)

  def spec = suite("EventTail")(
    test("covers every block exactly once and ends at the current one") {
      for {
        head <- Ref.make(BigInt(25))
        client <- fake(head)
        events <- EventTail.events(contract, config).runCollect.provide(ZLayer.succeed(client))
        ranges <- client.ranges.get
      } yield assertTrue(events.map(_.blockNumber) == Chunk.fromIterable(BigInt(1) to BigInt(25)), ranges == List[(BigInt, BigInt)]((1, 10), (11, 20), (21, 25)))
    },
    test("waits for new blocks when following, without asking for blocks that don't exist yet") {
      for {
        head <- Ref.make(BigInt(3))
        client <- fake(head)
        fiber <- EventTail.events(contract, config.copy(follow = true)).take(5).runCollect.provide(ZLayer.succeed(client)).fork
        _ <- TestClock.adjust(1.minute)
        before <- client.ranges.get
        _ <- head.set(5)
        _ <- TestClock.adjust(12.seconds)
        events <- fiber.join
      } yield assertTrue(before == List[(BigInt, BigInt)]((1, 3)), events.map(_.blockNumber.toInt) == Chunk(1, 2, 3, 4, 5))
    },
    test("retries a failed range instead of skipping it") {
      for {
        head <- Ref.make(BigInt(15))
        client <- fake(head, failures = 3)
        fiber <- EventTail.events(contract, config).runCollect.provide(ZLayer.succeed(client)).fork
        _ <- TestClock.adjust(1.minute)
        events <- fiber.join
      } yield assertTrue(events.size == 15)
    },
    test("fails once retries are exhausted") {
      for {
        head <- Ref.make(BigInt(15))
        client <- fake(head, failures = 100)
        result <- EventTail.events(contract, config.copy(retry = Schedule.recurs(2))).runCollect.provide(ZLayer.succeed(client)).either
      } yield assertTrue(result == Left(RpcException(-32000, "busy")))
    },
    test("reports unknown and malformed logs, and leaves them out of the typed events") {
      val logAt = (block: BigInt) =>
        block.toInt match {
          case 1 => log(1, topics = List(HexBytes("0xff")))
          case 2 => log(2, topics = Nil)
          case 3 => log(3, data = "0x")
          case 4 => log(4, topics = List(ping.topic, HexBytes("0x01"))) // same signature, other indexed count
          case _ => log(block)
        }
      for {
        head <- Ref.make(BigInt(5))
        client <- fake(head, logAt = logAt)
        decoded <- EventTail.decoded(contract, config).runCollect.provide(ZLayer.succeed(client))
        events <- EventTail.events(contract, config).runCollect.provide(ZLayer.succeed(client))
      } yield assertTrue(
        decoded.map(_.event).take(2) == Chunk(Left(DecodeError.UnknownEvent(Some(HexBytes("0xff")))), Left(DecodeError.UnknownEvent(None))),
        decoded(2).event.left.exists { case DecodeError.MalformedEvent(name, _) => name == "Ping"; case _ => false },
        decoded(3).event.isLeft,
        events.map(_.event) == Chunk(Ping(1))
      )
    },
    test("rejects a chunk size that would never advance") {
      for {
        head <- Ref.make(BigInt(5))
        client <- fake(head)
        result <- EventTail.raw(config.copy(chunkSize = 0)).runDrain.provide(ZLayer.succeed(client)).either
      } yield assertTrue(result.isLeft)
    }
  )
}
