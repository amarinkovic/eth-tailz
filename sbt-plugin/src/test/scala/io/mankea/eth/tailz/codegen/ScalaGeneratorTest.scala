package io.mankea.eth.tailz.codegen

import io.mankea.eth.tailz.abi._

class ScalaGeneratorTest extends munit.FunSuite {

  private def event(name: String, inputs: String, extra: String = "") = s"""{"type":"event","name":"$name","inputs":[$inputs]$extra}"""
  private def param(name: String, tpe: String, indexed: Boolean = false) = s"""{"name":"$name","type":"$tpe","indexed":$indexed}"""
  private def generate(events: String*) = ScalaGenerator.generate("a.b", "C", "C.json", Abi.parseEvents(events.mkString("[", ",", "]")))

  test("reads compiler artifacts and ignores everything but events") {
    val abi = s"""[{"type":"constructor"},{"type":"function","name":"f"},${event("E", "")}]"""
    assertEquals(Abi.parseEvents(s"""{"abi":$abi,"bytecode":"0x"}""").map(_.signature), List("E()"))
  }

  test("signatures use canonical types") {
    val pair = """{"name":"p","type":"tuple[2][]","internalType":"struct Lib.Pair[2][]","components":[{"name":"a","type":"uint"},{"name":"b","type":"string"}]}"""
    val List(e) = Abi.parseEvents(s"[${event("E", pair + "," + param("x", "function"))}]")
    assertEquals(e.signature, "E((uint256,string)[2][],bytes24)")
  }

  test("overloads get distinct names and exact repeats are dropped") {
    val code = generate(event("E", param("a", "bool")), event("E", param("a", "string")), event("E", param("b", "bool")), event("e", "")).code
    assertEquals("""final case class (\S+)\(""".r.findAllMatchIn(code).map(_.group(1)).toList, List("E", "E_2", "e_3"))
  }

  test("the same signature with other indexed parameters is kept, unless logs would be ambiguous") {
    val erc20 = event("T", param("a", "address", true) + "," + param("v", "uint256"))
    val erc721 = event("T", param("a", "address", true) + "," + param("v", "uint256", true))
    assert(generate(erc20, erc721).code.contains("T_2"))
    intercept[AbiException](generate(erc20, event("T", param("a", "address") + "," + param("v", "uint256", true))))
  }

  test("anonymous events are skipped and reported") {
    assertEquals(generate(event("E", "", ""","anonymous":true""")).skippedAnonymous, List("E()"))
  }

  test("bad input is reported") {
    List("nope", "{}", s"[${event("E", param("a", "fixed128x18"))}]").foreach(json => intercept[AbiException](Abi.parseEvents(json)))
  }
}
