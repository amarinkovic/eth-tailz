package io.mankea.eth.tailz

import io.mankea.eth.tailz.abi.*
import zio.test.*

object DynamicEventsSpec extends ZIOSpecDefault {

  private def word(n: Int) = f"$n%064x"
  private def event(name: String, inputs: String, extra: String = "") = s"""{"type":"event","name":"$name","inputs":[$inputs]$extra}"""
  private def param(name: String, tpe: String, indexed: Boolean = false, extra: String = "") =
    s"""{"name":"$name","type":"$tpe","indexed":$indexed$extra}"""

  private def contract(events: String*) = DynamicEvents.fromJson(events.mkString("[", ",", "]")).toOption.get

  private def decode(contract: ContractEvents[DynamicEvent], signature: String, topics: List[String], data: String) = {
    val spec = contract.specs.find(_.signature == signature).get
    contract.decode(RawLog(Address("0x00"), spec.topic :: topics.map(t => HexBytes("0x" + t)), HexBytes("0x" + data), 1, "0xabc", 0))
  }

  private val transfer = event("Transfer", param("from", "address", true) + "," + param("to", "address", true) + "," + param("value", "uint256"))

  def spec = suite("DynamicEvents")(
    test("reads indexed parameters from topics and the rest from data") {
      val Right(decoded) = decode(contract(transfer), "Transfer(address,address,uint256)", List(word(10), word(11)), word(500)): @unchecked
      assertTrue(
        decoded.get("value") == Some(AbiValue.Number(500)),
        decoded.get("to") == Some(AbiValue.Addr(Address("0x" + "0" * 39 + "b"))),
        decoded.toString == s"Transfer(0x${"0" * 39}a,0x${"0" * 39}b,500)"
      )
    },
    test("decodes structs and arrays, named after the Solidity struct when it is known") {
      val legs = s"""{"name":"legs","type":"tuple[]","components":[${param("amount", "uint128")},${param("memo", "string")}]}"""
      val order = param("order", "tuple", extra = s""","internalType":"struct Market.Order","components":[${param("id", "uint32")},$legs]""")
      // order at 32 | id, offset of legs | one leg, at 32 | amount, offset of memo, length, contents
      val data = List(32, 9, 64, 1, 32, 5, 64, 2).map(word).mkString + "6869" + "00" * 30
      val decoded = decode(contract(event("Placed", order)), "Placed((uint32,(uint128,string)[]))", Nil, data)
      assertTrue(decoded.map(_.toString) == Right("Placed(Order(9,List((5,hi))))"))
    },
    test("an indexed string is only available as its hash") {
      val decoded = decode(contract(event("Named", param("name", "string", true))), "Named(string)", List("ab" * 32), "")
      assertTrue(decoded.map(_.fields) == Right(List("name" -> AbiValue.Bytes(HexBytes("0x" + "ab" * 32)))))
    },
    test("tells events with the same signature apart by their indexed parameters") {
      val erc721 = event("Transfer", param("from", "address", true) + "," + param("to", "address", true) + "," + param("id", "uint256", true))
      val decoded = decode(contract(transfer, erc721, transfer), "Transfer(address,address,uint256)", List(word(1), word(2), word(3)), "")
      assertTrue(decoded.map(_.fields.map(_._1)) == Right(List("from", "to", "id")))
    },
    test("leaves out anonymous events and reports unusable ABIs") {
      val ambiguous = event("Transfer", param("from", "address") + "," + param("to", "address", true) + "," + param("value", "uint256", true))
      assertTrue(
        contract(event("Hidden", "", ""","anonymous":true""")).specs.isEmpty,
        DynamicEvents.fromJson("nope").isLeft,
        DynamicEvents.fromJson(s"[$transfer,$ambiguous]").isLeft,
        decode(contract(transfer), "Transfer(address,address,uint256)", Nil, "").isLeft
      )
    }
  )
}
