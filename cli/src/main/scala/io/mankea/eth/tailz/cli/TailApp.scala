package io.mankea.eth.tailz.cli

import io.mankea.eth.tailz.*
import zio.*
import zio.cli.*
import zio.cli.HelpDoc.Span.text

/** A command line app that prints the events of a contract:
  * {{{
  * object App extends TailApp("my-tail", MyContract.events)
  * }}}
  * Override [[render]] to change how an event is printed.
  */
abstract class TailApp[E](name: String, contract: ContractEvents[E], version: String = "0.1.0") extends ZIOCliDefault {

  def render(log: EventLog[E]): String = TailApp.render(log)

  // lazy, because ZIOCliDefault may read it before this class is initialised
  override lazy val cliApp = CliApp.make(
    name = name,
    version = version,
    summary = text("Ethereum Event Log Tail"),
    footer = HelpDoc.p("Let's stream some events!"),
    command = Command(name, TailApp.opts, TailApp.args).withHelp(HelpDoc.p("Stream ethereum log events"))
  ) { case ((forever: Boolean, pollingInterval: Duration, chunkSize: Int, rpcUrl: String), (contractAddress: String, blockNumber: BigInt)) =>
    TailApp
      .print(contract, TailConfig(contractAddress, blockNumber, forever, pollingInterval, chunkSize), render)
      .provide(EthClient.live(rpcUrl))
  }
}

private[cli] object TailApp {

  def render(log: EventLog[Any]): String = s"#${log.blockNumber} ${log.transactionHash} | ${log.logIndex} | ${log.event}"

  def print[E](contract: ContractEvents[E], config: TailConfig, render: EventLog[E] => String): ZIO[EthClient, Throwable, Unit] =
    EventTail.events(contract, config, printProgress).foreach(log => Console.printLine(render(log)))

  private val printProgress: Progress => UIO[Unit] = {
    case Progress.Fetched(from, to, logs) => Console.printLine(s"#$from -> #$to | $logs events").orDie
    case Progress.CaughtUp(_, interval) => Console.printLine(s"--- reached current block, sleeping for ${interval.getSeconds} seconds").orDie
    case Progress.CallFailed(description, e) => Console.printLine(s"Failed $description due to: ${e.getMessage}").orDie
  }

  val args = Args.text("contractAddress") ++ (Args.integer ?? "Starting block number")

  val opts =
    Options.boolean("forever", true).alias("f")
      ?? "This option causes tail to not stop when end of blockchain is reached, but rather to wait for additional blocks to be appended"
      ++ Options
        .integer("polling-interval")
        .alias("i")
        .map(_.intValue)
        .map(Duration.fromSeconds(_))
        .withDefault(12.seconds)
      ?? "Interval in seconds to poll for new blocks, makes sense with forever(f) option, defaults to 12s"
      ++ Options
        .integer("chunk-size")
        .alias("c")
        .map(_.intValue)
        .withDefault(10000)
      ?? "Number of blocks to query in one JSON RPC request, defaults to 10_000"
      ++ Options
        .text("rpc-url")
        .alias("r")
        .map(_.trim)
      ?? "RPC URL to Ethereum node"
}
