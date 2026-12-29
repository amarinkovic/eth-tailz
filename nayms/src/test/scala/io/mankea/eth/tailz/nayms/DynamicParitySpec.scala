package io.mankea.eth.tailz.nayms

import io.mankea.eth.tailz.*
import io.mankea.eth.tailz.abi.*
import zio.test.*

import scala.io.Source

/** The ABI read at runtime must give the same events as the code generated from it. */
object DynamicParitySpec extends ZIOSpecDefault {

  private val dynamic = DynamicEvents.fromJson(Source.fromResource("Nayms.json").mkString).toOption.get

  private def word(n: Int) = f"$n%064x"

  def spec = suite("DynamicEvents for Nayms")(
    test("knows the same events as the generated code") {
      def keys(contract: ContractEvents[?]) = contract.specs.map(s => (s.name, s.signature, s.topic, s.indexedCount)).toSet
      assertTrue(keys(dynamic) == keys(Nayms.events), dynamic.specs.size == Nayms.events.specs.size)
    },
    test("prints an event with a nested struct the same way") {
      val data = List(5, 2, 96, 64, 128, 1, 7, 1, 300).map(word).mkString
      val log = RawLog(Address("0x00"), List(Nayms.FeeScheduleAdded.spec.topic), HexBytes("0x" + data), 1, "0xabc", 0)
      assertTrue(dynamic.decode(log).map(_.toString) == Nayms.events.decode(log).map(_.toString), dynamic.decode(log).isRight)
    }
  )
}
