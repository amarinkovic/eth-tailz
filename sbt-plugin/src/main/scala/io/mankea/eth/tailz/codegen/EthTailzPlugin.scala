package io.mankea.eth.tailz.codegen

import io.mankea.eth.tailz.abi.{Abi, AbiException, Sourcify}
import sbt.*
import sbt.complete.DefaultParsers.spaceDelimited
import sbt.Keys.*
import sbt.nio.Keys.fileInputs

/** Generates typed events for every JSON ABI in `src/main/abi`. */
object EthTailzPlugin extends AutoPlugin {

  object autoImport {
    val ethTailzAbiDirectory = settingKey[File]("Directory with one JSON ABI or compiler artifact per contract")
    val ethTailzPackage = settingKey[String]("Package of the generated code")
    val ethTailzGenerate = taskKey[Seq[File]]("Generates Scala event types and decoders from the ABIs")
    val ethTailzSourcifyServer = settingKey[String]("Sourcify server that ethTailzFetchAbi asks for ABIs")
    val ethTailzFetchAbi = inputKey[File]("Saves the events of a verified contract as an ABI: ethTailzFetchAbi <chain id> <address> <name>")
  }
  import autoImport.*

  override def requires: Plugins = plugins.JvmPlugin
  override def trigger: PluginTrigger = noTrigger

  override lazy val projectSettings: Seq[Setting[?]] = Seq(
    ethTailzAbiDirectory := (Compile / sourceDirectory).value / "abi",
    ethTailzPackage := "contracts",
    ethTailzGenerate := {
      generate(ethTailzAbiDirectory.value, (Compile / sourceManaged).value / "eth-tailz", ethTailzPackage.value, streams.value.log)
    },
    ethTailzSourcifyServer := Sourcify.DefaultServer,
    ethTailzFetchAbi := {
      val arguments = spaceDelimited("<chain id> <address> <name>").parsed
      fetch(arguments, ethTailzAbiDirectory.value, ethTailzSourcifyServer.value, streams.value.log)
    },
    Compile / sourceGenerators += ethTailzGenerate.taskValue,
    Compile / ethTailzGenerate / fileInputs += ethTailzAbiDirectory.value.toGlob / "*.json"
  )

  private def generate(abiDirectory: File, outputDirectory: File, packageName: String, log: Logger): Seq[File] = {
    val abis = (abiDirectory * "*.json").get().sortBy(_.getName).map(file => objectName(file) -> file)
    abis.groupBy(_._1.toLowerCase).values.filter(_.size > 1).foreach { clash =>
      sys.error(s"These ABIs would generate the same object: ${clash.map(_._2.getName).mkString(", ")}")
    }
    if (abis.isEmpty) log.warn(s"No ABIs found in $abiDirectory")

    val outputs = abis.map { case (name, file) =>
      val result =
        try ScalaGenerator.generate(packageName, name, file.getName, Abi.parseEvents(IO.read(file)))
        catch { case e: AbiException => sys.error(s"$file: ${e.message}") }
      if (result.skippedAnonymous.nonEmpty)
        log.warn(s"${file.getName}: skipped anonymous events, which can't be recognised by signature: ${result.skippedAnonymous.mkString(", ")}")
      (outputDirectory / s"$name.scala", result.code)
    }

    val current = outputs.map(_._1).toSet
    IO.delete((outputDirectory * "*.scala").get().filterNot(current))
    // Unchanged files keep their timestamp, so nothing is recompiled
    outputs.foreach { case (file, code) => if (!file.exists || IO.read(file) != code) IO.write(file, code) }
    outputs.map(_._1)
  }

  private def fetch(arguments: Seq[String], abiDirectory: File, server: String, log: Logger): File = {
    val (chainId, address, name) = arguments match {
      case Seq(chain, address, name) if chain.nonEmpty && chain.forall(_.isDigit) && name.matches("[A-Za-z][A-Za-z0-9_]*") => (BigInt(chain), address, name)
      case _ => sys.error("Usage: ethTailzFetchAbi <chain id> <address> <name>, for example: ethTailzFetchAbi 1 0xA0b8...eB48 Usdc")
    }
    val file = abiDirectory / s"$name.json"
    try {
      // Events that the contract no longer emits are still in its old logs, so the ones already in the file are kept
      val existing =
        if (!file.exists) Nil
        else
          ujson.read(IO.read(file)).arrOpt.map(Abi.eventEntries(_)).getOrElse {
            sys.error(s"$file is not a plain JSON ABI, so it can't be updated. Choose another name.")
          }
      val fetched = Sourcify.fetch(chainId, address, server)
      val merged = Abi.mergeEntries(existing ++ fetched.entries)
      IO.write(file, ujson.write(merged, indent = 2) + "\n")

      fetched.unverified.foreach(a => log.warn(s"Implementation $a is not verified, so its events are missing"))
      val from = if (fetched.implementations.isEmpty) "" else s" and its implementations ${fetched.implementations.mkString(", ")}"
      val added = merged.value.size - existing.size
      log.info(s"Wrote ${merged.value.size} events of ${fetched.contractName}$from to $file${if (existing.isEmpty) "" else s", $added of them new"}")
      file
    } catch { case e: AbiException => sys.error(e.message) }
  }

  /** `my-token.json` becomes `MyToken`. */
  private def objectName(file: File): String = {
    val name = file.base.split("[^A-Za-z0-9_]+").filter(_.nonEmpty).map(_.capitalize).mkString
    if (name.isEmpty || name.head.isDigit) sys.error(s"${file.getName} can't be turned into a Scala object name, please rename it")
    name
  }
}
