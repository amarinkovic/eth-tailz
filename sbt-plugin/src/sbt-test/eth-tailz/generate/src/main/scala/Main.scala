import example.contracts.AwkwardNames
import example.contracts.AwkwardNames.*
import io.mankea.eth.tailz.*
import io.mankea.eth.tailz.abi.*
import io.mankea.eth.tailz.cli.TailApp

object App extends TailApp("example", AwkwardNames.events)

@main def check(): Unit = {
  def word(n: Int) = f"$n%064x"
  // order at 32 | id, offset of legs | one leg, at 32 | amount, offset of memo, length, contents
  val data = scala.List(32, 9, 64, 1, 32, 5, 64, 1).map(word).mkString + "ff" + "00" * 31
  val log = RawLog(Address("0x00"), scala.List(Order.spec.topic), HexBytes("0x" + data), 1, "0x", 0)

  val description = AwkwardNames.events.decode(log) match {
    case Right(Order(Order_2(id, scala.List(leg)))) => s"$id ${leg.amount} ${leg.memo}"
    case other => other.toString
  }
  assert(description == "9 5 0xff", description)
  assert(App.cliApp != null)
}
