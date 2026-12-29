package io.mankea.eth.tailz.nayms

import io.mankea.eth.tailz.*
import io.mankea.eth.tailz.abi.*
import zio.test.*

object NaymsSpec extends ZIOSpecDefault {

  private def word(n: Int) = f"$n%064x"

  private def log(spec: EventSpec[?], topics: List[String], data: String) =
    RawLog(Address("0x00"), spec.topic :: topics.map(HexBytes(_)), HexBytes("0x" + data), 1, "0xabc", 0)

  def spec = suite("Nayms")(
    test("ERC-20 Transfer has the well-known topic") {
      assertTrue(Nayms.Transfer.spec.topic == "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef")
    },
    test("decodes an event with a nested struct into its type") {
      // entityId, feeType, offset of feeSchedule | offsets of its arrays, then the arrays
      val data = List(5, 2, 96, 64, 128, 1, 7, 1, 300).map(word).mkString
      val expected = Nayms.FeeScheduleAdded(
        entityId = HexBytes("0x" + word(5)),
        feeType = 2,
        feeSchedule = Nayms.FeeSchedule(receiver = List(HexBytes("0x" + word(7))), basisPoints = List(300))
      )
      assertTrue(Nayms.events.decode(log(Nayms.FeeScheduleAdded.spec, Nil, data)) == Right(expected))
    }
  )
}
