package chipyard.example

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

// Fixed inputs; the expected columns come from fixed_case.py (the Python reference).
class LinearAttentionFixedSpec extends AnyFlatSpec with Matchers {
  private val d = 4

  private val b     = Seq(0L, 7L, 6L, 4L)
  private val k     = Seq(4L, 8L, 0L, 6L)
  private val w     = Seq(2L, 0L, 5L, 9L)
  private val v     = Seq(7L, 7L, 7L, 7L)
  private val alpha = Seq(5L, 1L, 8L, 4L)

  // S_{t-1} columns in streaming order (j = 0..d-1)
  private val sCols: Seq[Seq[Long]] = Seq(
      Seq(5L, 3L, 1L, 9L),
      Seq(7L, 6L, 4L, 8L),
      Seq(5L, 4L, 4L, 2L),
      Seq(0L, 5L, 8L, 0L)
    )

  // Expected S_t columns from Python (unsigned 32-bit)
  private val expected: Seq[Seq[Long]] = Seq(
      Seq(4294963249L, 4294959155L, 8L, 4294961224L),
      Seq(4294962915L, 4294958470L, 32L, 4294960704L),
      Seq(4294965797L, 4294964252L, 32L, 4294965018L),
      Seq(4294966428L, 4294965565L, 64L, 4294965994L)
    )

  private def pokeVec(vec: Vec[UInt], xs: Seq[Long]): Unit =
    xs.zipWithIndex.foreach { case (x, i) => vec(i).poke(BigInt(x).U) }

  "LinearAttention" should "produce the same output as the Python reference" in {
    val p = VecUnitParams(d = d, elemWidth = 32)

    simulate(new LinearAttention(p)) { dut =>
      dut.io.cfg.valid.poke(false.B)
      dut.io.sIn.valid.poke(false.B)
      dut.io.sOut.ready.poke(true.B)
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)

      def waitFor(cond: => Boolean, what: String): Unit = {
        var n = 0
        while (!cond) {
          dut.clock.step()
          n += 1
          require(n < 2000, s"timeout waiting for $what")
        }
      }

      pokeVec(dut.io.cfg.bits.b, b)
      pokeVec(dut.io.cfg.bits.k, k)
      pokeVec(dut.io.cfg.bits.w, w)
      pokeVec(dut.io.cfg.bits.v, v)
      pokeVec(dut.io.cfg.bits.alpha, alpha)
      dut.io.cfg.valid.poke(true.B)
      waitFor(dut.io.cfg.ready.peek().litToBoolean, "cfg ready")
      dut.clock.step()
      dut.io.cfg.valid.poke(false.B)

      for (j <- 0 until d) {
        pokeVec(dut.io.sIn.bits, sCols(j))
        dut.io.sIn.valid.poke(true.B)
        waitFor(dut.io.sIn.ready.peek().litToBoolean, s"sIn ready (col $j)")
        dut.clock.step()
        dut.io.sIn.valid.poke(false.B)

        waitFor(dut.io.sOut.valid.peek().litToBoolean, s"sOut valid (col $j)")
        val hw = (0 until d).map(i => dut.io.sOut.bits(i).peek().litValue)
        println(s"col $j  hw=${hw.mkString(", ")}")
        println(s"       py=${expected(j).mkString(", ")}")
        for (i <- 0 until d)
          dut.io.sOut.bits(i).expect(BigInt(expected(j)(i)).U)
        dut.clock.step()
      }
    }
  }
}