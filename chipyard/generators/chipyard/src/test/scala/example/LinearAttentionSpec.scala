package chipyard.example

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class LinearAttentionSpec extends AnyFlatSpec with Matchers {
  private val d      = 4
  private val mask32 = 0xFFFFFFFFL

  // Software model. S is a list of d columns, each with d elements.
  private def golden(b: Seq[Long], k: Seq[Long], w: Seq[Long], v: Seq[Long],
                     alpha: Seq[Long], sCols: Seq[Seq[Long]]): Seq[Seq[Long]] = {
    val e = b.zip(k).map { case (x, y) => x * y }
    val z = w.zip(v).map { case (x, y) => x * y }
    sCols.zipWithIndex.map { case (col, j) =>
      val sbar  = col.zip(alpha).map { case (s, al) => s * al }
      val dot   = sbar.zip(e).map { case (s, x) => s * x }.sum
      val sigma = z(j) - dot
      sbar.zip(k).map { case (s, kk) => (s + sigma * kk) & mask32 }   // wraps like the hardware
    }
  }

  private def pokeVec(vec: Vec[UInt], xs: Seq[Long]): Unit =
    xs.zipWithIndex.foreach { case (x, i) => vec(i).poke(BigInt(x).U) }

  "LinearAttention" should "match the software model over two timesteps" in {
    val p   = VecUnitParams(d = d, elemWidth = 32)
    val rnd = new scala.util.Random(1)
    def rv(): Seq[Long] = Seq.fill(d)(rnd.nextInt(10).toLong)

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

      for (step <- 0 until 2) {
        val (b, k, w, v, alpha) = (rv(), rv(), rv(), rv(), rv())
        val sCols    = Seq.fill(d)(rv())
        val expected = golden(b, k, w, v, alpha, sCols)

        // send this timestep's vectors
        pokeVec(dut.io.cfg.bits.b, b)
        pokeVec(dut.io.cfg.bits.k, k)
        pokeVec(dut.io.cfg.bits.w, w)
        pokeVec(dut.io.cfg.bits.v, v)
        pokeVec(dut.io.cfg.bits.alpha, alpha)
        dut.io.cfg.valid.poke(true.B)
        waitFor(dut.io.cfg.ready.peek().litToBoolean, s"cfg ready (step $step)")
        dut.clock.step()                         // transfer happens on this edge
        dut.io.cfg.valid.poke(false.B)

        // stream the columns in, check each result column
        for (j <- 0 until d) {
          pokeVec(dut.io.sIn.bits, sCols(j))
          dut.io.sIn.valid.poke(true.B)
          waitFor(dut.io.sIn.ready.peek().litToBoolean, s"sIn ready (step $step, col $j)")
          dut.clock.step()
          dut.io.sIn.valid.poke(false.B)

          waitFor(dut.io.sOut.valid.peek().litToBoolean, s"sOut valid (step $step, col $j)")
          for (i <- 0 until d)
            dut.io.sOut.bits(i).expect(BigInt(expected(j)(i)).U)
          dut.clock.step()                       // consume (sOut.ready is held high)
        }
      }
    }
  }
}