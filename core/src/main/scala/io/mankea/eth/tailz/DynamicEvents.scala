package io.mankea.eth.tailz

import io.mankea.eth.tailz.abi.*

/** A value decoded from an ABI that is only known at runtime. It prints like the matching generated type. */
enum AbiValue {
  case Number(value: BigInt)
  case Bool(value: Boolean)
  case Addr(value: Address)
  case Bytes(value: HexBytes)
  case Text(value: String)
  case Sequence(values: List[AbiValue])

  /** @param name name of the Solidity struct, when the compiler recorded it */
  case Struct(name: Option[String], fields: List[(String, AbiValue)])

  override def toString: String = this match {
    case Number(value) => value.toString
    case Bool(value) => value.toString
    case Addr(value) => value
    case Bytes(value) => value
    case Text(value) => value
    case Sequence(values) => values.toString
    case Struct(name, fields) => fields.map(_._2).mkString(name.getOrElse("") + "(", ",", ")")
  }
}

/** An event decoded from an ABI that is only known at runtime.
  *
  * @param fields
  *   parameters by their Solidity name, which is empty for unnamed ones
  */
final case class DynamicEvent(name: String, signature: String, fields: List[(String, AbiValue)]) {
  def get(field: String): Option[AbiValue] = fields.collectFirst { case (`field`, value) => value }

  override def toString: String = fields.map(_._2).mkString(s"$name(", ",", ")")
}

/** Decodes events without generated code, for when the ABI is not known at compile time. */
object DynamicEvents {

  /** Takes a plain JSON ABI, or a Foundry, Hardhat or Truffle artifact that has it under `abi`. */
  def fromJson(json: String): Either[AbiException, ContractEvents[DynamicEvent]] =
    try fromAbi(Abi.parseEvents(json))
    catch { case e: AbiException => Left(e) }

  /** Anonymous events are left out, because they can't be recognised by signature. */
  def fromAbi(events: List[AbiEvent]): Either[AbiException, ContractEvents[DynamicEvent]] =
    try Right(new ContractEvents(Abi.distinct(events.filterNot(_.anonymous)).map(spec)))
    catch { case e: AbiException => Left(e) }

  private def spec(event: AbiEvent): EventSpec[DynamicEvent] = {
    val params = event.params.map { param =>
      // An indexed value that doesn't fit in one word is replaced by its hash, and can't be recovered
      val tpe = if (param.indexed && !param.tpe.isInstanceOf[AbiType.Word]) AbiType.FixedBytes(32) else param.tpe
      (param.name, param.indexed, decoder(tpe))
    }
    new EventSpec[DynamicEvent](event.name, event.signature, event.indexedCount)(reader =>
      DynamicEvent(
        event.name,
        event.signature,
        params.map { case (name, indexed, decoder) => name -> (if (indexed) reader.indexed(decoder) else reader.data(decoder)) }
      )
    )
  }

  private def decoder(tpe: AbiType): AbiDecoder[AbiValue] = tpe match {
    case AbiType.Integer(true, bits) => AbiDecoder.int(bits).map(AbiValue.Number(_))
    case AbiType.Integer(false, bits) => AbiDecoder.uint(bits).map(AbiValue.Number(_))
    case AbiType.FixedBytes(length) => AbiDecoder.fixedBytes(length).map(AbiValue.Bytes(_))
    case AbiType.Address => AbiDecoder.address.map(AbiValue.Addr(_))
    case AbiType.Bool => AbiDecoder.bool.map(AbiValue.Bool(_))
    case AbiType.Bytes => AbiDecoder.bytes.map(AbiValue.Bytes(_))
    case AbiType.Str => AbiDecoder.string.map(AbiValue.Text(_))
    case AbiType.Array(element, None) => AbiDecoder.list(decoder(element)).map(AbiValue.Sequence(_))
    case AbiType.Array(element, Some(length)) => AbiDecoder.fixedList(decoder(element), length).map(AbiValue.Sequence(_))
    case struct: AbiType.Struct =>
      val fields = struct.fields.map(field => field.name -> decoder(field.tpe))
      AbiDecoder.struct(struct.isDynamic, struct.fieldsSize) { reader =>
        AbiValue.Struct(struct.declaredName, fields.map { case (name, decoder) => name -> reader.next(decoder) })
      }
  }
}
