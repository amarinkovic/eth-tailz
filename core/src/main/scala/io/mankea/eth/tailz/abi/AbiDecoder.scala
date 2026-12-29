package io.mankea.eth.tailz.abi

import java.nio.charset.StandardCharsets
import java.util.Arrays

final case class AbiDecodingException(message: String) extends RuntimeException(message)

/** Decodes one Solidity ABI type.
  *
  * Decoders are normally referenced from generated code. They use no reflection, which keeps them usable in a GraalVM native image.
  *
  * @param isDynamic
  *   whether the enclosing tuple stores an offset to the value instead of the value itself
  * @param headSize
  *   bytes taken up in the head of the enclosing tuple
  */
final class AbiDecoder[+A] private (
    val isDynamic: Boolean,
    val headSize: Int,
    private[abi] val decodeAt: (Array[Byte], Int) => A
) {
  def map[B](f: A => B): AbiDecoder[B] = new AbiDecoder(isDynamic, headSize, (data, pos) => f(decodeAt(data, pos)))
}

object AbiDecoder {

  private val WordSize = 32

  private def static[A](size: Int)(f: (Array[Byte], Int) => A): AbiDecoder[A] = new AbiDecoder(false, size, f)
  private def dynamic[A](f: (Array[Byte], Int) => A): AbiDecoder[A] = new AbiDecoder(true, WordSize, f)

  private def fail(message: String): Nothing = throw AbiDecodingException(message)

  private def slice(data: Array[Byte], from: Int, size: Int): Array[Byte] = {
    if (from < 0 || size < 0 || from.toLong + size > data.length) fail(s"needed $size bytes at offset $from but the data has ${data.length}")
    Arrays.copyOfRange(data, from, from + size)
  }

  private def unsigned(data: Array[Byte], pos: Int): BigInt = BigInt(1, slice(data, pos, WordSize))

  /** Reads an offset or a length. Neither can exceed the size of the data. */
  private def size(data: Array[Byte], pos: Int): Int = {
    val value = unsigned(data, pos)
    if (value > data.length) fail(s"offset or length $value exceeds the ${data.length} bytes of data")
    value.toInt
  }

  def uint(bits: Int): AbiDecoder[BigInt] = static(WordSize) { (data, pos) =>
    val value = unsigned(data, pos)
    if (value.bitLength > bits) fail(s"value $value does not fit in uint$bits")
    value
  }

  def int(bits: Int): AbiDecoder[BigInt] = static(WordSize) { (data, pos) =>
    val value = BigInt(slice(data, pos, WordSize))
    if (value.bitLength > bits - 1) fail(s"value $value does not fit in int$bits")
    value
  }

  /** `uint8` to `uint24` */
  def smallUint(bits: Int): AbiDecoder[Int] = uint(bits).map(_.bigInteger.intValueExact)

  /** `int8` to `int32` */
  def smallInt(bits: Int): AbiDecoder[Int] = int(bits).map(_.bigInteger.intValueExact)

  /** `uint32` to `uint56` */
  def longUint(bits: Int): AbiDecoder[Long] = uint(bits).map(_.bigInteger.longValueExact)

  /** `int40` to `int64` */
  def longInt(bits: Int): AbiDecoder[Long] = int(bits).map(_.bigInteger.longValueExact)

  val bool: AbiDecoder[Boolean] = uint(1).map(_ == 1)

  val address: AbiDecoder[Address] = uint(160).map { value =>
    val digits = value.toString(16)
    Address("0x" + "0" * (40 - digits.length) + digits)
  }

  def fixedBytes(length: Int): AbiDecoder[HexBytes] = static(WordSize) { (data, pos) =>
    HexBytes.fromBytes(slice(data, pos, WordSize).take(length))
  }

  private val rawBytes: AbiDecoder[Array[Byte]] = dynamic((data, pos) => slice(data, pos + WordSize, size(data, pos)))

  val bytes: AbiDecoder[HexBytes] = rawBytes.map(HexBytes.fromBytes)

  val string: AbiDecoder[String] = rawBytes.map(new String(_, StandardCharsets.UTF_8))

  /** `T[]` */
  def list[A](element: AbiDecoder[A]): AbiDecoder[List[A]] = dynamic { (data, pos) =>
    val length = size(data, pos)
    val start = pos + WordSize
    if (length.toLong * element.headSize > data.length - start) fail(s"array of $length elements exceeds the data")
    elements(element, length, data, start)
  }

  /** `T[length]` */
  def fixedList[A](element: AbiDecoder[A], length: Int): AbiDecoder[List[A]] =
    new AbiDecoder(
      element.isDynamic,
      if (element.isDynamic) WordSize else element.headSize * length,
      (data, pos) => elements(element, length, data, pos)
    )

  /** A struct. `headSize` is the total size of its fields' heads. `read` must take the fields in declaration order. */
  def struct[A](isDynamic: Boolean, headSize: Int)(read: AbiReader => A): AbiDecoder[A] =
    new AbiDecoder(isDynamic, if (isDynamic) WordSize else headSize, (data, pos) => read(new AbiReader(data, pos)))

  private def elements[A](element: AbiDecoder[A], length: Int, data: Array[Byte], start: Int): List[A] = {
    val reader = new AbiReader(data, start)
    List.fill(length)(reader.next(element))
  }

  private[abi] def resolve(data: Array[Byte], base: Int, head: Int): Int = base + size(data, head)
}

/** Reads consecutive values of a tuple whose encoding begins at `base`. */
final class AbiReader private[tailz] (data: Array[Byte], base: Int) {

  private var head = base

  def next[A](decoder: AbiDecoder[A]): A = {
    val position = if (decoder.isDynamic) AbiDecoder.resolve(data, base, head) else head
    head += decoder.headSize
    decoder.decodeAt(data, position)
  }
}
