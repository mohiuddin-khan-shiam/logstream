ThisBuild / version := "0.1.0"
ThisBuild / scalaVersion := "3.10.1"
ThisBuild / organization := "io.logstream"

lazy val root = (project in file("."))
  .settings(
    name := "logstream",
    description := "Type-safe, immutable Scala 3 log-aggregation and windowed anomaly-detection pipeline",
    licenses := Seq("MIT" -> url("https://opensource.org/licenses/MIT")),
    scalacOptions ++= Seq(
      "-deprecation",
      "-feature",
      "-unchecked",
      "-Wunused:imports"
    ),
    libraryDependencies ++= Seq(
      "org.scalameta" %% "munit" % "1.0.0" % Test
    ),
    testFrameworks += new TestFramework("munit.Framework"),
    Compile / mainClass := Some("io.logstream.Main")
  )
