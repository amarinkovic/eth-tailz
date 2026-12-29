// Shared with the sbt plugin, so this module has to compile with Scala 2.12 as well
package io.mankea.eth.tailz.abi

import scala.collection.mutable

import scala.util.control.NonFatal

final case class AbiException(message: String) extends RuntimeException(message)

sealed trait AbiType {

  /** The type as it appears in an event signature. */
  def canonical: String
  def isDynamic: Boolean

  /** Bytes taken up in the head of the enclosing tuple. */
  def headSize: Int
}

object AbiType {
  final case class Integer(signed: Boolean, bits: Int) extends Word(if (signed) s"int$bits" else s"uint$bits")
  final case class FixedBytes(length: Int) extends Word(s"bytes$length")
  case object Address extends Word("address")
  case object Bool extends Word("bool")
  case object Bytes extends Dynamic("bytes")
  case object Str extends Dynamic("string")

  final case class Array(element: AbiType, length: Option[Int]) extends AbiType {
    def canonical: String = s"${element.canonical}[${length.getOrElse("")}]"
    def isDynamic: Boolean = length.isEmpty || element.isDynamic
    def headSize: Int = if (isDynamic) 32 else length.get * element.headSize
  }

  /** @param declaredName name of the Solidity struct, when the compiler recorded it */
  final case class Struct(declaredName: Option[String], fields: List[Param]) extends AbiType {
    def canonical: String = fields.map(_.tpe.canonical).mkString("(", ",", ")")
    def isDynamic: Boolean = fields.exists(_.tpe.isDynamic)
    def fieldsSize: Int = fields.map(_.tpe.headSize).sum
    def headSize: Int = if (isDynamic) 32 else fieldsSize
  }

  sealed abstract class Word(val canonical: String) extends AbiType {
    def isDynamic: Boolean = false
    def headSize: Int = 32
  }

  sealed abstract class Dynamic(val canonical: String) extends AbiType {
    def isDynamic: Boolean = true
    def headSize: Int = 32
  }
}

final case class Param(name: String, tpe: AbiType, indexed: Boolean)

final case class AbiEvent(name: String, params: List[Param], anonymous: Boolean) {
  def signature: String = params.map(_.tpe.canonical).mkString(s"$name(", ",", ")")
  def indexedCount: Int = params.count(_.indexed)
}

object Abi {

  private val ArrayType = """(.*)\[(\d*)\]""".r
  private val IntegerType = """(u?)int(\d*)""".r
  private val FixedBytesType = """bytes(\d+)""".r
  private val StructName = """struct (?:.*\.)?([\w$]+)(?:\[\d*\])*""".r

  /** Reads the events of a plain JSON ABI, or of a Foundry, Hardhat or Truffle artifact that has it under `abi`. */
  def parseEvents(json: String): List[AbiEvent] = {
    val root =
      try ujson.read(json)
      catch { case NonFatal(e) => throw AbiException(s"not valid JSON: ${e.getMessage}") }
    eventEntries(root).map(parseEvent)
  }

  /** The JSON of each event, as it is in the ABI. */
  def eventEntries(root: ujson.Value): List[ujson.Value] =
    root.arrOpt
      .orElse(root.objOpt.flatMap(_.get("abi")).flatMap(_.arrOpt))
      .getOrElse(throw AbiException("expected a JSON array, or an object with an 'abi' array"))
      .toList
      .filter(text(_, "type").contains("event"))

  def parseEvent(entry: ujson.Value): AbiEvent = {
    val name = text(entry, "name").getOrElse(throw AbiException("found an event without a name"))
    AbiEvent(name, params(entry, "inputs", name), flag(entry, "anonymous"))
  }

  /** Drops exact repeats, which ABIs merged from several facets or libraries contain. */
  def distinct(events: List[AbiEvent]): List[AbiEvent] = {
    val seen = mutable.Map.empty[(String, Int), AbiEvent]
    events.filter { event =>
      val key = (event.signature, event.indexedCount)
      seen.get(key) match {
        case None =>
          seen(key) = event
          true
        case Some(other) if other.params.map(_.indexed) == event.params.map(_.indexed) => false
        case Some(_) =>
          throw AbiException(s"${event.signature} is declared twice with different indexed parameters, so its logs would be ambiguous")
      }
    }
  }

  /** Joins the events of several ABIs into one JSON array. Of events that are decoded the same way, the first is kept. */
  def mergeEntries(entries: List[ujson.Value]): ujson.Arr = {
    val seen = mutable.Set.empty[(String, List[Boolean], Boolean)]
    ujson.Arr.from(entries.filter { entry =>
      val event = parseEvent(entry)
      seen.add((event.signature, event.params.map(_.indexed), event.anonymous))
    })
  }

  private def params(json: ujson.Value, key: String, context: String): List[Param] =
    json.obj.get(key).flatMap(_.arrOpt).map(_.toList).getOrElse(Nil).map { p =>
      val name = text(p, "name").getOrElse("")
      val tpe = text(p, "type").getOrElse(throw AbiException(s"parameter '$name' of $context has no type"))
      Param(name, parseType(tpe, p, context), flag(p, "indexed"))
    }

  private def parseType(tpe: String, json: ujson.Value, context: String): AbiType = tpe match {
    case ArrayType(element, length) =>
      val size = if (length.isEmpty) None else Some(length.toInt)
      AbiType.Array(parseType(element, json, context), size)
    case "tuple" =>
      val declared = text(json, "internalType").collect { case StructName(name) => name }
      AbiType.Struct(declared, params(json, "components", context))
    case IntegerType(unsigned, bits) => AbiType.Integer(unsigned.isEmpty, if (bits.isEmpty) 256 else bits.toInt)
    case FixedBytesType(length) => AbiType.FixedBytes(length.toInt)
    case "address" => AbiType.Address
    case "bool" => AbiType.Bool
    case "bytes" => AbiType.Bytes
    case "string" => AbiType.Str
    case "function" => AbiType.FixedBytes(24)
    case other => throw AbiException(s"unsupported type '$other' in $context")
  }

  private def text(json: ujson.Value, key: String): Option[String] = json.objOpt.flatMap(_.get(key)).flatMap(_.strOpt)
  private def flag(json: ujson.Value, key: String): Boolean = json.objOpt.flatMap(_.get(key)).flatMap(_.boolOpt).getOrElse(false)
}
