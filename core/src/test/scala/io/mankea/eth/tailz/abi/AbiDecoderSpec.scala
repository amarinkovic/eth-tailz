package io.mankea.eth.tailz.abi

import org.web3j.abi.FunctionEncoder
import org.web3j.abi.datatypes.{Address as W3Address, Bool, DynamicArray, DynamicBytes, DynamicStruct, StaticStruct, Type, Utf8String}
import org.web3j.abi.datatypes.generated.*
import zio.test.*

import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Uses web3j's encoder as an independent reference. */
object AbiDecoderSpec extends ZIOSpecDefault {

  private def encode(values: Type[?]*): Array[Byte] =
    Hex.decode(FunctionEncoder.encodeConstructor(values.map(_.asInstanceOf[Type[?]]).asJava.asInstanceOf[java.util.List[Type[?]]]))

  private def reader(values: Type[?]*) = new AbiReader(encode(values*), 0)

  private def bytes32(fill: Int) = Array.fill(32)(fill.toByte)
  private val someAddress = "0x00000000000000000000000000000000000000Ab"

  private case class Inner(id: Int, name: String)
  private val inner = AbiDecoder.struct(isDynamic = true, headSize = 64)(r => Inner(r.next(AbiDecoder.smallUint(8)), r.next(AbiDecoder.string)))

  private case class Point(x: BigInt, y: BigInt)
  private val point = AbiDecoder.struct(isDynamic = false, headSize = 64)(r => Point(r.next(AbiDecoder.uint(256)), r.next(AbiDecoder.uint(256))))

  def spec = suite("AbiDecoder")(
    test("integers over their whole range") {
      check(Gen.bigInt(BigInt(0), (BigInt(1) << 256) - 1), Gen.bigInt(-(BigInt(1) << 255), (BigInt(1) << 255) - 1), Gen.long) { (u, i, l) =>
        val r = reader(new Uint256(u.bigInteger), new Int256(i.bigInteger), new Int64(l))
        assertTrue(r.next(AbiDecoder.uint(256)) == u, r.next(AbiDecoder.int(256)) == i, r.next(AbiDecoder.longInt(64)) == l)
      }
    },
    test("strings and bytes of any length") {
      check(Gen.string(Gen.unicodeChar.filterNot(_.isSurrogate)), Gen.listOf(Gen.byte)) { (s, b) =>
        val r = reader(new Utf8String(s), new DynamicBytes(b.toArray))
        assertTrue(r.next(AbiDecoder.string) == s, r.next(AbiDecoder.bytes) == Hex.encode(b.toArray))
      }
    },
    test("static and dynamic values mixed") {
      val r = reader(
        new W3Address(someAddress),
        new Utf8String("hello"),
        new Bool(true),
        new DynamicArray(classOf[Bytes32], new Bytes32(bytes32(1)), new Bytes32(bytes32(2))),
        new Bytes4(Array[Byte](1, 2, 3, -1))
      )
      assertTrue(
        r.next(AbiDecoder.address) == someAddress.toLowerCase,
        r.next(AbiDecoder.string) == "hello",
        r.next(AbiDecoder.bool),
        r.next(AbiDecoder.list(AbiDecoder.fixedBytes(32))) == List("0x" + "01" * 32, "0x" + "02" * 32),
        r.next(AbiDecoder.fixedBytes(4)) == "0x010203ff"
      )
    },
    test("structs, static ones inline and dynamic ones by offset") {
      val r = reader(
        new StaticStruct(new Uint256(1), new Uint256(2)),
        new DynamicStruct(new Uint8(7), new Utf8String("seven")),
        new Uint256(99)
      )
      assertTrue(r.next(point) == Point(1, 2), r.next(inner) == Inner(7, "seven"), r.next(AbiDecoder.uint(256)) == BigInt(99))
    },
    test("arrays of dynamic structs") {
      val r = reader(
        new DynamicArray(classOf[DynamicStruct], new DynamicStruct(new Uint8(1), new Utf8String("a")), new DynamicStruct(new Uint8(2), new Utf8String("b" * 40)))
      )
      assertTrue(r.next(AbiDecoder.list(inner)) == List(Inner(1, "a"), Inner(2, "b" * 40)))
    },
    test("fixed-size arrays, static ones inline and dynamic ones by offset") {
      // Written out from the ABI specification: uint8[2], string[1], uint256
      def word(n: Int) = f"$n%064x"
      val data = Hex.decode(List(1, 2, 128, 9, 32, 2).map(word).mkString + "6869" + "00" * 30)
      val r = new AbiReader(data, 0)
      assertTrue(
        r.next(AbiDecoder.fixedList(AbiDecoder.smallUint(8), 2)) == List(1, 2),
        r.next(AbiDecoder.fixedList(AbiDecoder.string, 1)) == List("hi"),
        r.next(AbiDecoder.uint(256)) == BigInt(9)
      )
    },
    test("rejects truncated data, huge lengths and values out of range") {
      val huge = Hex.decode("0" * 62 + "20" + "f" * 64)
      assertTrue(
        Try(new AbiReader(Array.empty, 0).next(AbiDecoder.uint(256))).isFailure,
        Try(new AbiReader(huge, 0).next(AbiDecoder.list(AbiDecoder.uint(256)))).isFailure,
        Try(new AbiReader(huge, 0).next(AbiDecoder.bytes)).isFailure,
        Try(reader(new Uint256(256)).next(AbiDecoder.smallUint(8))).isFailure,
        Try(reader(new Uint256(2)).next(AbiDecoder.bool)).isFailure
      )
    }
  )
}
