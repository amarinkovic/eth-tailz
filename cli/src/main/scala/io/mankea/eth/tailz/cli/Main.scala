package io.mankea.eth.tailz.cli

import io.mankea.eth.tailz.*
import io.mankea.eth.tailz.abi.{AbiException, Sourcify}
import zio.*
import zio.cli.*
import zio.cli.HelpDoc.Span.text

import java.nio.file.{Files, Path}

/** Prints the events of any contract. Its ABI is read from a file, or looked up on Sourcify when the contract is verified. */
object Main extends ZIOCliDefault {

  private val abiOption = Options.file("abi", Exists.Yes).optional
    ?? "JSON ABI of the contract. Without it, the ABI of a verified contract is fetched from sourcify.dev, including the implementations of a proxy"

  private def fromFile(path: Path): Task[ContractEvents[DynamicEvent]] =
    ZIO.attemptBlocking(Files.readString(path)).flatMap(json => ZIO.fromEither(DynamicEvents.fromJson(json))).mapError(explain(s"Can't use $path"))

  private def fromSourcify(contractAddress: String): ZIO[EthClient, Throwable, ContractEvents[DynamicEvent]] =
    (for {
      chainId <- ZIO.serviceWithZIO[EthClient](_.chainId)
      fetched <- ZIO.attemptBlocking(Sourcify.fetch(chainId, contractAddress))
      contract <- ZIO.fromEither(DynamicEvents.fromAbi(fetched.events))
      from = if (fetched.implementations.isEmpty) "" else s" and its implementations ${fetched.implementations.mkString(", ")}"
      _ <- Console.printLine(s"Using ${contract.specs.size} events of ${fetched.contractName}$from, from sourcify.dev")
      _ <- ZIO.foreachDiscard(fetched.unverified)(a => Console.printLine(s"Implementation $a is not verified, so its events are missing"))
    } yield contract).mapError(explain("Can't get the ABI"))

  private def explain(what: String)(error: Throwable): Throwable = error match {
    case AbiException(message) => new RuntimeException(s"$what: $message. Pass an ABI with --abi.")
    case other => other
  }

  val cliApp = CliApp.make(
    name = "eth-tailz",
    version = "0.1.0",
    summary = text("Ethereum Event Log Tail"),
    footer = HelpDoc.p("Let's stream some events!"),
    command = Command("eth-tailz", TailApp.opts ++ abiOption, TailApp.args).withHelp(HelpDoc.p("Stream the log events of any contract"))
  ) {
    case (
          (forever: Boolean, pollingInterval: Duration, chunkSize: Int, rpcUrl: String, abi: Option[Path] @unchecked),
          (contractAddress: String, blockNumber: BigInt)
        ) =>
      abi
        .fold(fromSourcify(contractAddress))(fromFile)
        .flatMap(TailApp.print(_, TailConfig(contractAddress, blockNumber, forever, pollingInterval, chunkSize), TailApp.render))
        .provide(EthClient.live(rpcUrl))
        .catchAll(error => Console.printLineError(s"Error: ${Option(error.getMessage).getOrElse(error)}") *> exit(ExitCode.failure))
  }
}
