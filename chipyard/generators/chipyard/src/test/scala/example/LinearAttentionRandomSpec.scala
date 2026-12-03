package chipyard.example

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.sys.process._

// Random inputs + golden outputs come from python/gen_vectors.py (the Python reference).
// This spec runs that script, parses its output and checks the hardware against it.
//
// Knobs (environment variables):
//   LA_SEED   seed for the generator (default: random; printed so a failure can be replayed)
//   LA_N      number of test cases (default 20)
//   LA_MAX    exclusive upper bound on random values (default 2^32, full range)
//   LA_PY_DIR folder that holds gen_vectors.py (default /opt/mounted-chipyard/python)
//   LA_PYTHON python executable (default python3)
class LinearAttentionRandomSpec extends AnyFlatSpec with Matchers {
  private val d     = 4
  private val width = 32

  case class TestCase(
    b: Seq[BigInt], k: Seq[BigInt], w: Seq[BigInt], v: Seq[BigInt], alpha: Seq[BigInt],
    sIn: Seq[Seq[BigInt]],   // S_{t-1} columns, streaming order
    sOut: Seq[Seq[BigInt]]   // golden S_t columns, streaming order
  )

  private def runGenerator(seed: Long, n: Int): Seq[TestCase] = {
    val pyDir  = sys.env.getOrElse("LA_PY_DIR", "/opt/mounted-chipyard/python")
    val python = sys.env.getOrElse("LA_PYTHON", "python3")
    val script = new java.io.File(pyDir, "gen_vectors.py")
    require(script.isFile, s"cannot find ${script.getPath}; set LA_PY_DIR to the folder that holds gen_vectors.py")

    val cmd = Seq(python, script.getPath, "--seed", seed.toString, "--n", n.toString,
                  "--d", d.toString, "--width", width.toString) ++
              sys.env.get("LA_MAX").toSeq.flatMap(m => Seq("--max", m))
    println(s"running: ${cmd.mkString(" ")}")
    parse(cmd.!!)   // !! throws if the script exits non-zero
  }

  private def parse(text: String): Seq[TestCase] = {
    val lines = text.linesIterator.map(_.trim).filter(_.nonEmpty).toVector
    val hdr   = lines.head.split("\\s+")
    require(hdr(1).toInt == d && hdr(3).toInt == width,
      s"generator header '${lines.head}' does not match d=$d width=$width")

    val cases = Seq.newBuilder[TestCase]
    var vecs  = Map.empty[String, Seq[BigInt]]
    var sIn, sOut = Map.empty[Int, Seq[BigInt]]
    for (line <- lines.tail) {
      val f = line.split("\\s+").toSeq
      f.head match {
        case "case" => vecs = Map.empty; sIn = Map.empty; sOut = Map.empty
        case "sin"  => sIn  += f(1).toInt -> f.drop(2).map(BigInt(_))
        case "sout" => sOut += f(1).toInt -> f.drop(2).map(BigInt(_))
        case "end"  =>
          cases += TestCase(vecs("b"), vecs("k"), vecs("w"), vecs("v"), vecs("alpha"),
                            (0 until d).map(sIn), (0 until d).map(sOut))
        case name   => vecs += name -> f.tail.map(BigInt(_))
      }
    }
    cases.result()
  }

  private def pokeVec(vec: Vec[UInt], xs: Seq[BigInt]): Unit =
    xs.zipWithIndex.foreach { case (x, i) => vec(i).poke(x.U) }

  "LinearAttention" should "match the Python reference on random inputs" in {
    val seed  = sys.env.get("LA_SEED").map(_.toLong).getOrElse(scala.util.Random.nextInt(1 << 30).toLong)
    val n     = sys.env.get("LA_N").map(_.toInt).getOrElse(20)
    println(s"LinearAttentionRandomSpec: seed=$seed n=$n  (replay with LA_SEED=$seed)")

    val cases = runGenerator(seed, n)
    cases.size shouldBe n

    val p = VecUnitParams(d = d, elemWidth = width)
    simulate(new LinearAttention(p)) { dut =>
      dut.io.cfg.valid.poke(false.B)
      dut.io.sIn.valid.poke(false.B)
      dut.io.sOut.ready.poke(true.B)
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)

      def waitFor(cond: => Boolean, what: String): Unit = {
        var cycles = 0
        while (!cond) {
          dut.clock.step()
          cycles += 1
          require(cycles < 2000, s"timeout waiting for $what")
        }
      }

      for ((tc, c) <- cases.zipWithIndex) {
        println(s"case $c")
        println(s"  b     = ${tc.b.mkString(", ")}")
        println(s"  k     = ${tc.k.mkString(", ")}")
        println(s"  w     = ${tc.w.mkString(", ")}")
        println(s"  v     = ${tc.v.mkString(", ")}")
        println(s"  alpha = ${tc.alpha.mkString(", ")}")
        for (j <- 0 until d) println(s"  S_prev[:,$j] = ${tc.sIn(j).mkString(", ")}")

        pokeVec(dut.io.cfg.bits.b, tc.b)
        pokeVec(dut.io.cfg.bits.k, tc.k)
        pokeVec(dut.io.cfg.bits.w, tc.w)
        pokeVec(dut.io.cfg.bits.v, tc.v)
        pokeVec(dut.io.cfg.bits.alpha, tc.alpha)
        dut.io.cfg.valid.poke(true.B)
        waitFor(dut.io.cfg.ready.peek().litToBoolean, s"cfg ready (case $c)")
        dut.clock.step()
        dut.io.cfg.valid.poke(false.B)

        for (j <- 0 until d) {
          pokeVec(dut.io.sIn.bits, tc.sIn(j))
          dut.io.sIn.valid.poke(true.B)
          waitFor(dut.io.sIn.ready.peek().litToBoolean, s"sIn ready (case $c, col $j)")
          dut.clock.step()
          dut.io.sIn.valid.poke(false.B)

          waitFor(dut.io.sOut.valid.peek().litToBoolean, s"sOut valid (case $c, col $j)")
          val hw = (0 until d).map(i => dut.io.sOut.bits(i).peek().litValue)
          val ok = if (hw == tc.sOut(j)) "ok" else "MISMATCH"
          println(s"  col $j  hw=${hw.mkString(", ")}")
          println(s"         py=${tc.sOut(j).mkString(", ")}  $ok")
          withClue(s"seed=$seed case $c col $j\n  inputs: $tc\n  hw=$hw\n  py=${tc.sOut(j)}\n") {
            hw shouldBe tc.sOut(j)
          }
          dut.clock.step()
        }
      }
      println(s"LinearAttentionRandomSpec: all $n cases passed (seed=$seed)")
    }
  }
}
