package io.mankea.eth.tailz.abi

/** A 20-byte address as lower-case `0x`-prefixed hex. */
opaque type Address <: String = String
object Address {
  def apply(value: String): Address = value.toLowerCase
}

/** Raw bytes (`bytes`, `bytesN`, or the hash of an indexed dynamic value) as lower-case `0x`-prefixed hex. */
opaque type HexBytes <: String = String
object HexBytes {
  def apply(value: String): HexBytes = value.toLowerCase
  def fromBytes(bytes: Array[Byte]): HexBytes = Hex.encode(bytes)
}

private[tailz] object Hex {

  def encode(bytes: Array[Byte]): String = {
    val out = new StringBuilder(2 + bytes.length * 2).append("0x")
    bytes.foreach { b =>
      out.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16))
    }
    out.toString
  }

  def decode(hex: String): Array[Byte] = {
    val digits = hex.stripPrefix("0x")
    if (digits.length % 2 != 0) throw AbiDecodingException(s"hex string has an odd number of digits: ${digits.length}")
    Array.tabulate(digits.length / 2) { i =>
      val hi = Character.digit(digits.charAt(i * 2), 16)
      val lo = Character.digit(digits.charAt(i * 2 + 1), 16)
      if (hi < 0 || lo < 0) throw AbiDecodingException(s"invalid hex at byte $i")
      ((hi << 4) | lo).toByte
    }
  }
}
