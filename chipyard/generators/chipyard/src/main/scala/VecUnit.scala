package chipyard.example

import chisel3._
import chisel3.util._

case class VecUnitParams(
  d: Int = 8,          // vector dimension
  elemWidth: Int = 32  // bits per element
) {
  require(d > 0 && elemWidth > 0)
}

object VecISA {
  val NOP     = 0x00
  val VEC_VEC_ADD = 0x01
  val VEC_VEC_MUL = 0x02 // element wise
  // val SCALAR_VEC_ADD = 0x03
  val SCALAR_VEC_MUL = 0x04
  val VEC_VEC_DOT = 0x05
}

// class VecUnitIO(p: VecUnitParams) extends Bundle {
//   // One vector in, with the slot (0 or 1) it should be stored into
//   val in = Flipped(Decoupled(new Bundle {
//     val vec  = Vec(2, Vec(p.d, UInt(p.elemWidth.W)))
//     val slotMask = UInt(2.W)
//     val op = UInt(8.W)
//     val scalar = UInt(p.elemWidth.W)
//   }))
//   // One vector out
//   val out = Decoupled(Vec(p.d, UInt(p.elemWidth.W)))
//   // Status: which of the two storage slots hold valid data
//   val slotValid = Output(Vec(2, Bool()))
// }

class VecUnitCmd(p: VecUnitParams) extends Bundle {
  val vec      = Vec(2, Vec(p.d, UInt(p.elemWidth.W)))
  val slotMask = UInt(2.W)
  val op       = UInt(8.W)
  val scalar   = UInt(p.elemWidth.W)
}

class VecUnitIO(p: VecUnitParams) extends Bundle {
  val in        = Flipped(Decoupled(new VecUnitCmd(p)))
  val out       = Decoupled(Vec(p.d, UInt(p.elemWidth.W)))
  val slotValid = Output(Vec(2, Bool()))
}

class VecUnit(p: VecUnitParams) extends Module {
  val io = IO(new VecUnitIO(p))
  val w = p.elemWidth

  // Storage for two vectors
  val store = Reg(Vec(2, Vec(p.d, UInt(w.W))))
  val valid = RegInit(VecInit(Seq.fill(2)(false.B)))
  io.slotValid := valid

  // Latched op state
  val opReg       = RegInit(VecISA.NOP.U(8.W))
  val scalarReg   = Reg(UInt(w.W))
  val execPending = RegInit(false.B)

  // Result
  val outReg      = Reg(Vec(p.d, UInt(w.W)))
  val outValid    = RegInit(false.B)
  // val bothValid   = valid(0) && valid(1)

  // Write path: store the incoming vector into the selected slot

  val knownOps = Seq(VecISA.VEC_VEC_ADD, VecISA.VEC_VEC_MUL,
                   VecISA.SCALAR_VEC_MUL, VecISA.VEC_VEC_DOT)
  val opKnown  = knownOps.map(o => io.in.bits.op === o.U).reduce(_ || _)

  io.in.ready := !execPending && !outValid
  when(io.in.fire) {
    // two input vectors -> able to two to either vector reg every cycle
    for (i <- 0 until 2) {
      when(io.in.bits.slotMask(i)) {
        store(i)  := io.in.bits.vec(i)
        valid(i)  := true.B
      }
    }
    opReg       := io.in.bits.op
    scalarReg   := io.in.bits.scalar
    execPending := opKnown
  }  

  // compute
  val a = store(0)
  val b = store(1)

  when(execPending) {
    execPending := false.B
    outValid    := true.B
    outReg.foreach(_ := 0.U)   // default: zeros

    switch(opReg) {
      is(VecISA.VEC_VEC_ADD.U) {
        for (i <- 0 until p.d) outReg(i) := a(i) + b(i)
      }
      is(VecISA.VEC_VEC_MUL.U) {
        for (i <- 0 until p.d) outReg(i) := (a(i) * b(i))(w - 1, 0)
      }
      is(VecISA.SCALAR_VEC_MUL.U) {
        for (i <- 0 until p.d) outReg(i) := (a(i) * scalarReg)(w - 1, 0)
      }
      is(VecISA.VEC_VEC_DOT.U) {
        val prods = (0 until p.d).map(i => (a(i) * b(i))(w - 1, 0))
        outReg(0) := prods.reduce(_ + _)   // linear chain; switch to a tree if timing needs it
      }
    }
  }

  io.out.valid := outValid
  io.out.bits  := outReg
  when(io.out.fire) {
    outValid := false.B
    // valid(0) := false.B   // free both slots once the result is consumed
    // valid(1) := false.B
  }
}