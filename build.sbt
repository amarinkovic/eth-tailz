import _root_.io.mankea.eth.tailz.codegen.EthTailzPlugin

val zioVersion = "2.1.28"
val web3jVersion = "4.14.0"

// The published modules stay on the 3.3 LTS, so that projects on any later Scala 3 can use them
val libraryScalaVersion = "3.3.9"

ThisBuild / organization := "io.mankea"
ThisBuild / version := "0.1.0-SNAPSHOT"

val githubPackages = Seq(
  githubOwner := "amarinkovic",
  githubRepository := "eth-tailz",
  githubTokenSource := TokenSource.Environment("GITHUB_TOKEN") || TokenSource.GitConfig("github.token")
)

addCommandAlias("generateCliNativeConfig", "nayms / nativeImageRunAgent")
addCommandAlias("compileCliNativeBinary", "nayms / nativeImage")
addCommandAlias("generateCliNativeConfigAndBinary", "generateCliNativeConfig;compileCliNativeBinary")

lazy val root = Project(id = "eth-tailz", base = file("."))
  .aggregate(abi, core, cli, sbtEthTailz, nayms)
  .settings(githubPackages)
  .settings(publish / skip := true)

val ujson = "com.lihaoyi" %% "ujson" % "4.4.3"
val munit = "org.scalameta" %% "munit" % "1.3.7" % Test

// Reads ABIs and fetches them from Sourcify. Its sources are also compiled into the sbt plugin, with Scala 2.12
lazy val abi = project
  .settings(githubPackages)
  .settings(
    name := "eth-tailz-abi",
    scalaVersion := libraryScalaVersion,
    libraryDependencies ++= Seq(ujson, munit)
  )

// Decoding and streaming
lazy val core = project
  .dependsOn(abi)
  .settings(githubPackages)
  .settings(
    name := "eth-tailz-core",
    scalaVersion := libraryScalaVersion,
    libraryDependencies ++= Seq(
      "dev.zio" %% "zio" % zioVersion,
      "dev.zio" %% "zio-streams" % zioVersion,
      "org.web3j" % "core" % web3jVersion,
      "dev.zio" %% "zio-test" % zioVersion % Test,
      "dev.zio" %% "zio-test-sbt" % zioVersion % Test
    )
  )

// Ready-made command line app
lazy val cli = project
  .dependsOn(core)
  .settings(githubPackages)
  .settings(
    name := "eth-tailz-cli",
    scalaVersion := libraryScalaVersion,
    libraryDependencies += "dev.zio" %% "zio-cli" % "0.8.3"
  )

// Generates event types from ABIs. It is also compiled into this build, see project/eth-tailz.sbt
lazy val sbtEthTailz = Project(id = "sbt-eth-tailz", base = file("sbt-plugin"))
  .enablePlugins(SbtPlugin)
  .settings(githubPackages)
  .settings(
    Compile / unmanagedSourceDirectories += (abi / Compile / scalaSource).value,
    libraryDependencies ++= Seq(ujson, munit),
    scriptedLaunchOpts += s"-Dplugin.version=${version.value}",
    scriptedBufferLog := false,
    scriptedDependencies := scriptedDependencies.dependsOn(abi / publishLocal, core / publishLocal, cli / publishLocal).value
  )

// Example application
lazy val nayms = project
  .dependsOn(cli)
  .enablePlugins(NativeImagePlugin, EthTailzPlugin)
  .settings(githubPackages)
  .settings(
    scalaVersion := "3.9.0",
    publish / skip := true,
    ethTailzPackage := "io.mankea.eth.tailz.nayms",
    Test / unmanagedResourceDirectories += ethTailzAbiDirectory.value,
    libraryDependencies ++= Seq(
      "dev.zio" %% "zio-config" % "4.1.3",
      "ch.qos.logback" % "logback-classic" % "1.5.32",
      "dev.zio" %% "zio-test" % zioVersion % Test,
      "dev.zio" %% "zio-test-sbt" % zioVersion % Test
    ),
    Compile / mainClass := Some("io.mankea.eth.tailz.nayms.App"),

    // sbt-native-image configs
    nativeImageOptions := {
      Seq(
        "--no-fallback",
        "--install-exit-handlers",
        "--diagnostics-mode",
        "-Djdk.http.auth.tunneling.disabledSchemes=",
      )
    },
    nativeImageInstalled := true,
    nativeImageAgentMerge := true,
    nativeImageOptions += s"-H:ConfigurationFileDirectories=${(Compile / resourceDirectory).value}/META-INF/native-image",
    nativeImageAgentOutputDir := (Compile / resourceDirectory).value / "META-INF/native-image",
    nativeImageOutput := (ThisBuild / baseDirectory).value / "target/eth-tailz", // The generated executable binary

    Global / excludeLintKeys ++= Set(nativeImageVersion, nativeImageJvm), // Wrongly reported as unused keys by sbt
  )
