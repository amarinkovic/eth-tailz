// Builds the plugin's sources into this build, so that the nayms module uses the plugin exactly as it is in the repo.
Compile / unmanagedSourceDirectories ++= Seq("sbt-plugin", "abi").map(baseDirectory.value.getParentFile / _ / "src" / "main" / "scala")

// Keep in sync with sbt-plugin in build.sbt
libraryDependencies += "com.lihaoyi" %% "ujson" % "4.4.3"
