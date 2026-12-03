package chipyard.example

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers



class VecUnitSpec extends AnyFlatSpec with Matchers {

  private def resetDut(dut: VecUnit): Unit = {
    dut.io.in.valid.poke(false.B)
    dut.io.out.ready.poke(false.B)
    dut.reset.poke(true.B)
    dut.clock.step()
    dut.reset.poke(false.B)
  }

  // Send one transaction and step through load + execute (2 edges).
  private def issue(dut: VecUnit, op: Int, mask: Int,
                    v0: Seq[Int], v1: Seq[Int], scalar: Int = 0): Unit = {
    dut.io.in.ready.expect(true.B)
    dut.io.in.valid.poke(true.B)
    dut.io.in.bits.op.poke(op.U)
    dut.io.in.bits.slotMask.poke(mask.U)
    dut.io.in.bits.scalar.poke(scalar.U)
    v0.zipWithIndex.foreach { case (x, i) => dut.io.in.bits.vec(0)(i).poke(x.U) }
    v1.zipWithIndex.foreach { case (x, i) => dut.io.in.bits.vec(1)(i).poke(x.U) }
    dut.clock.step()                    // edge 1: slots load, op latched
    dut.io.in.valid.poke(false.B)
    dut.clock.step()                    // edge 2: execute stage runs
  }

  // Check the result, then consume it.
  private def expectOut(dut: VecUnit, expected: Seq[Int]): Unit = {
    dut.io.out.valid.expect(true.B)
    expected.zipWithIndex.foreach { case (x, i) => dut.io.out.bits(i).expect(x.U) }
    dut.io.out.ready.poke(true.B)
    dut.clock.step()
    dut.io.out.ready.poke(false.B)
    dut.io.out.valid.expect(false.B)
  }

  private val vecA  = Seq(1, 2, 3, 4)
  private val vecB  = Seq(10, 20, 30, 40)
  private val zeros = Seq(0, 0, 0, 0)

  "VecUnit" should "do VEC_VEC_ADD" in {
    simulate(new VecUnit(VecUnitParams(d = 4, elemWidth = 32))) { dut =>
      resetDut(dut)
      issue(dut, VecISA.VEC_VEC_ADD, mask = 3, vecA, vecB)
      expectOut(dut, Seq(11, 22, 33, 44))
    }
  }

  it should "do VEC_VEC_MUL (element wise)" in {
    simulate(new VecUnit(VecUnitParams(d = 4, elemWidth = 32))) { dut =>
      resetDut(dut)
      issue(dut, VecISA.VEC_VEC_MUL, mask = 3, vecA, vecB)
      expectOut(dut, Seq(10, 40, 90, 160))
    }
  }

  it should "do SCALAR_VEC_MUL using slot 0 and the scalar" in {
    simulate(new VecUnit(VecUnitParams(d = 4, elemWidth = 32))) { dut =>
      resetDut(dut)
      issue(dut, VecISA.SCALAR_VEC_MUL, mask = 1, vecA, zeros, scalar = 3)
      expectOut(dut, Seq(3, 6, 9, 12))
    }
  }

  it should "do VEC_VEC_DOT with the result in element 0" in {
    simulate(new VecUnit(VecUnitParams(d = 4, elemWidth = 32))) { dut =>
      resetDut(dut)
      issue(dut, VecISA.VEC_VEC_DOT, mask = 3, vecA, vecB)
      expectOut(dut, Seq(300, 0, 0, 0))     // 10 + 40 + 90 + 160
    }
  }

  it should "load slots independently on NOP and reuse stored vectors" in {
    simulate(new VecUnit(VecUnitParams(d = 4, elemWidth = 32))) { dut =>
      resetDut(dut)

      issue(dut, VecISA.NOP, mask = 1, vecA, zeros)       // write slot 0 only
      dut.io.slotValid(0).expect(true.B)
      dut.io.slotValid(1).expect(false.B)
      dut.io.out.valid.expect(false.B)                 // NOP produces no output

      issue(dut, VecISA.NOP, mask = 2, zeros, vecB)       // write slot 1 only
      dut.io.slotValid(0).expect(true.B)               // slot 0 must survive
      dut.io.slotValid(1).expect(true.B)

      // mask = 0: input vectors are ignored, op runs on what's stored
      issue(dut, VecISA.VEC_VEC_ADD, mask = 0, Seq(99, 99, 99, 99), Seq(99, 99, 99, 99))
      expectOut(dut, Seq(11, 22, 33, 44))
    }
  }

  it should "hold off new inputs until the result is consumed" in {
    simulate(new VecUnit(VecUnitParams(d = 4, elemWidth = 32))) { dut =>
      resetDut(dut)
      issue(dut, VecISA.VEC_VEC_ADD, mask = 3, vecA, vecB)
      dut.io.out.valid.expect(true.B)
      dut.io.in.ready.expect(false.B)                  // result waiting, input blocked
      expectOut(dut, Seq(11, 22, 33, 44))
      dut.io.in.ready.expect(true.B)                   // unblocked after consume
    }
  }

  it should "wrap on overflow at elemWidth" in {
    simulate(new VecUnit(VecUnitParams(d = 2, elemWidth = 8))) { dut =>
      resetDut(dut)
      issue(dut, VecISA.VEC_VEC_ADD, mask = 3, Seq(200, 255), Seq(100, 1))
      expectOut(dut, Seq(44, 0))                       // 300 mod 256, 256 mod 256
      issue(dut, VecISA.VEC_VEC_MUL, mask = 3, Seq(20, 16), Seq(20, 16))
      expectOut(dut, Seq(144, 0))                      // 400 mod 256, 256 mod 256
    }
  }
}