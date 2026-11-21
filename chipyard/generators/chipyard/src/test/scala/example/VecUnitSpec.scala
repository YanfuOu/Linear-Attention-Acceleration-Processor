package chipyard.example

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class VecUnitSpec extends AnyFlatSpec with Matchers {
  "VecUnit" should "add the two stored vectors" in {
    val p = VecUnitParams(d = 4, elemWidth = 32)

    simulate(new VecUnit(p)) { dut =>
      dut.io.out.ready.poke(false.B)
      dut.io.in.valid.poke(false.B)

        def write(mask: Int, v0: Seq[Int], v1: Seq[Int]): Unit = {
            dut.io.in.valid.poke(true.B)
            dut.io.in.bits.slotMask.poke(mask.U)
            v0.zipWithIndex.foreach { case (x, i) => dut.io.in.bits.vec(0)(i).poke(x.U) }
            v1.zipWithIndex.foreach { case (x, i) => dut.io.in.bits.vec(1)(i).poke(x.U) }
            dut.clock.step()
            dut.io.in.valid.poke(false.B)
        }

        write(3, Seq(1, 2, 3, 4), Seq(10, 20, 30, 40))   // both slots in one cycle
      dut.io.slotValid(0).expect(true.B)
      dut.io.slotValid(1).expect(true.B)

      dut.clock.step()                      // one cycle for the compute stage
      dut.io.out.valid.expect(true.B)
      Seq(11, 22, 33, 44).zipWithIndex.foreach { case (x, i) =>
        dut.io.out.bits(i).expect(x.U)
      }

      dut.io.out.ready.poke(true.B)         // consume the result
      dut.clock.step()
      dut.io.out.valid.expect(false.B)
      dut.io.slotValid(0).expect(false.B)
      dut.io.slotValid(1).expect(false.B)
    }
  }
}