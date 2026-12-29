# eth-tailz

Typed, purely functional streaming of Ethereum event logs for any contract, implemented in Scala with [ZIO](https://zio.dev/reference/stream/zstream/) and [web3j](https://github.com/web3j/web3j).

There are two ways to use it:

- **Generated types.** Give it a contract's ABI and it generates a Scala type and decoder for every event at compile time. Use them to build an app on typed events.
- **No code generation.** Tail any contract from the command line. The ABI is read at runtime, from a file or from [Sourcify](https://sourcify.dev) when the contract is verified.

| Module | Artifact | Contents |
|---|---|---|
| `abi` | `eth-tailz-abi` | Reads ABIs and fetches them from Sourcify |
| `core` | `eth-tailz-core` | Event decoding and streaming, includes `abi` |
| `cli` | `eth-tailz-cli` | Command line apps, includes `core` |
| `sbt-plugin` | `sbt-eth-tailz` | Generates event types from ABIs |
| `nayms` | not published | Example app for [nayms/contracts-v3](https://github.com/nayms/contracts-v3) |

### Tail any contract

```zsh
make tail ARGS="--rpc-url $RPC_URL --forever 0xContractAddress 17088059"
```

For a verified contract that is all it takes. The ABI comes from sourcify.dev, which is sent the chain id and the contract address. For a proxy it includes the events of the current implementations, such as the facets of a diamond. Events that only older implementations emitted are missing, so logs of those are skipped.

Use `--abi MyToken.json` for a contract that isn't verified, or to decode with an ABI of your own.

### Generate types for your contract

The artifacts aren't published yet. Run `make publish-local` in this repository to install them on your machine. You need sbt 1.x and Scala 3.3.9 or later.

1. Add the plugin to `project/plugins.sbt`:

```scala
addSbtPlugin("io.mankea" % "sbt-eth-tailz" % "0.1.0-SNAPSHOT")
```

2. Enable it in `build.sbt`:

```scala
enablePlugins(EthTailzPlugin)
ethTailzPackage := "com.example.contracts"
libraryDependencies += "io.mankea" %% "eth-tailz-cli" % "0.1.0-SNAPSHOT" // or eth-tailz-core
```

3. Save the ABI as `src/main/abi/MyToken.json`. Both a plain JSON ABI and a Foundry, Hardhat or Truffle artifact work. The file name becomes the name of the generated object, and there can be any number of files.

   For a verified contract, `sbt "ethTailzFetchAbi <chain id> <address> MyToken"` saves it for you from Sourcify. Run it again after the contract is upgraded: new events are added and the ones already in the file are kept, since old logs still contain them. Commit the file.

4. Print the events from the command line:

```scala
import com.example.contracts.MyToken
import io.mankea.eth.tailz.cli.TailApp

object App extends TailApp("my-token-tail", MyToken.events)
```

```zsh
sbt "runMain App --forever --rpc-url $RPC_URL 0xContractAddress 17088059"
```

Or handle them in code:

```scala
import com.example.contracts.MyToken
import io.mankea.eth.tailz.*
import zio.*

val program = EventTail
  .events(MyToken.events, TailConfig("0xContractAddress", fromBlock = 17088059, follow = true))
  .foreach { log =>
    log.event match {
      case MyToken.Transfer(from, to, value) => Console.printLine(s"$from sent $value to $to")
      case _ => ZIO.unit
    }
  }
  .provide(EthClient.live(rpcUrl))
```

`EventTail.decoded` also returns the logs that could not be decoded, and `EventTail.raw` returns all logs as they are. Combine contracts with `A.events ++ B.events`, for example when a proxy emits events from several ABIs.

When the ABI is only known at runtime, `DynamicEvents.fromJson(abi)` gives a `ContractEvents[DynamicEvent]` to use in the same way. A `DynamicEvent` holds its fields by name as `AbiValue`s, and prints like the generated type. Overloaded events keep their Solidity name, and a struct whose name is not in the ABI prints as a tuple.

### How types are mapped

| Solidity | Scala |
|---|---|
| `uint8` to `uint24`, `int8` to `int32` | `Int` |
| `uint32` to `uint56`, `int40` to `int64` | `Long` |
| larger integers | `BigInt` |
| `address` | `Address`, a `String` |
| `bytes`, `bytesN` | `HexBytes`, a `String` |
| `bool`, `string` | `Boolean`, `String` |
| `T[]`, `T[n]` | `List[T]` |
| structs | a case class |

- An indexed `string`, `bytes`, array or struct is stored on chain only as its hash, so it becomes a `HexBytes`.
- Leading underscores are dropped from parameter names. Unnamed parameters become `arg0`, `arg1` and so on, by position.
- Overloaded events are numbered: `Foo`, `Foo_2`.
- Anonymous events are skipped with a warning, because they can't be recognised by signature.

### When the node fails

Failed calls are retried with exponential backoff for about 4 minutes, then the stream fails. No block range is skipped. Change this with `TailConfig.retry`. If the node limits the block range of a request, lower `chunkSize`.

### Development

```zsh
sbt test                        # unit tests
sbt "sbt-eth-tailz / scripted"  # uses the plugin from a separate project, publishes to ~/.ivy2/local
```

The `nayms` module uses the plugin straight from its sources, see `project/eth-tailz.sbt`. Its ABI holds the events of [`@nayms/contracts`](https://www.npmjs.com/package/@nayms/contracts) 3.9.3 (MIT).

### Build native image

The example application can be built as a native binary executable, that does not require the JVM runtime. Run the following to produce the native binary:

```zsh
sbt "nayms / nativeImage"
```

Native image descriptors are produced by running the app with an agent:

```zsh
sbt "nayms / nativeImageRunAgent"
```

Executable binary `eth-tailz` will be available inside the `target` folder.

Run it by giving it a contract address and a block number from which to start streaming. For example, you can run:

```zsh
./target/eth-tailz --forever --polling-interval 12 --chunk-size 10000 --rpc-url $ETH_MAINNET_RPC_URL 0x39e2f550fef9ee15b459d16bD4B243b04b1f60e5 17088059
```

### Metals MCP server

This project ships with a `.mcp.json` that points Claude Code at a [Metals](https://scalameta.org/metals/) MCP server on `http://localhost:37765/mcp`. Start it from the project root with:

```zsh
metals-mcp --workspace . --client claude --port 37765
```

Then run `/mcp` in Claude Code to confirm the `metals` server connects. See [Scala with Claude Code](https://www.yannmoisan.com/scala-with-claude-code.html) for more background.

### Workaround GraalVM issues

Current version of this code works with Graal VM Java 21. 

Sbt native image plugin uses [Coursier](https://get-coursier.io/) to detect java. Make sure to have Graal VM installed via Coursier.

Make sure to set `GRAAL_HOME` environment variable pointing to a GraalVM installation folder. 

You might also get the following error:

```java
[error] Failed to automatically install native-image. To fix this problem, install native-image manually and start sbt with the environment variable 'NATIVE_IMAGE_INSTALLED=true'
```

In that case make sure to have `NATIVE_IMAGE_INSTALLED` environment variable set to `true`.
