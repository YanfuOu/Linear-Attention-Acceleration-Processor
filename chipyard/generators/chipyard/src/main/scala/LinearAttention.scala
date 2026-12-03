package chipyard.example

import chisel3._
import chisel3.util._

// Per-timestep inputs: the five d-vectors the algorithm needs.
class LinAttnCfg(p: VecUnitParams) extends Bundle {
  val b     = Vec(p.d, UInt(p.elemWidth.W))
  val k     = Vec(p.d, UInt(p.elemWidth.W))
  val w     = Vec(p.d, UInt(p.elemWidth.W))
  val v     = Vec(p.d, UInt(p.elemWidth.W))
  val alpha = Vec(p.d, UInt(p.elemWidth.W))
}

class LinAttnIO(p: VecUnitParams) extends Bundle {
  val cfg  = Flipped(Decoupled(new LinAttnCfg(p)))              // one transfer per timestep
  val sIn  = Flipped(Decoupled(Vec(p.d, UInt(p.elemWidth.W))))  // S_{t-1}[:, j], j = 0..d-1, in order
  val sOut = Decoupled(Vec(p.d, UInt(p.elemWidth.W)))           // S_t[:, j], same order
}

object LAState extends ChiselEnum {
  val sIdle, sEIssue, sEWait, sZIssue, sZWait,
      sLoadAlpha, sLoadE, sLoadK,
      sNeedS, sScaleIssue, sScaleWait, sDotIssue, sDotWait, sSigma,
      sSkIssue, sSkWait, sUpdIssue, sUpdWait, sSend = Value
}

/**
 * Linear attention state update on one 2x2 VecBlock (4 VecUnits), column by column:
 *
 *   e = b (.) k          z = w (.) v                         (once per timestep)
 *   for each column j:
 *     sbar_j  = alpha (.) S[:, j]
 *     dot_j   = sbar_j . e
 *     sigma_j = z_j - dot_j                                  (scalar subtract, done here)
 *     S_t[:,j] = sbar_j + sigma_j * k
 *
 * Unit assignment inside the block (the VecBlock controller routes by address):
 *   0 SCALE : e, z at start; then alpha stays in slot 0, S column goes in slot 1 (VEC_VEC_MUL)
 *   1 DOT   : e stays in slot 0, sbar_j goes in slot 1 (VEC_VEC_DOT, result in element 0)
 *   2 SK    : k stays in slot 0, sigma_j goes in the scalar field (SCALAR_VEC_MUL)
 *   3 UPD   : sbar_j in slot 0, sigma_j * k in slot 1 (VEC_VEC_ADD)
 *
 * Units only ever talk to the block's controller; this module talks to the block
 * only through its BlockIO and does all the hand-offs between units.
 * First version: strictly serial, one command in flight at a time.
 */
class LinearAttention(p: VecUnitParams) extends Module {
  val io = IO(new LinAttnIO(p))
  import LAState._
  val w = p.elemWidth

  val U_SCALE = 0
  val U_DOT   = 1
  val U_SK    = 2
  val U_UPD   = 3

  val blk = Module(new VecBlock(p, level = 1))

  val state    = RegInit(sIdle)
  val colIdx   = RegInit(0.U(log2Ceil(math.max(p.d, 2)).W))
  val cfgReg   = Reg(new LinAttnCfg(p))
  val eReg     = Reg(Vec(p.d, UInt(w.W)))
  val zReg     = Reg(Vec(p.d, UInt(w.W)))
  val sColReg  = Reg(Vec(p.d, UInt(w.W)))
  val sbarReg  = Reg(Vec(p.d, UInt(w.W)))
  val skReg    = Reg(Vec(p.d, UInt(w.W)))
  val updReg   = Reg(Vec(p.d, UInt(w.W)))
  val dotReg   = Reg(UInt(w.W))
  val sigmaReg = Reg(UInt(w.W))

  val zeroVec = VecInit(Seq.fill(p.d)(0.U(w.W)))

  // ---- defaults ----
  io.cfg.ready      := state === sIdle
  io.sIn.ready      := false.B
  io.sOut.valid     := false.B
  io.sOut.bits      := updReg
  blk.io.cmd.valid  := false.B
  blk.io.cmd.bits   := 0.U.asTypeOf(new BlockCmd(p, 1))
  blk.io.resp.ready := false.B

  // Drive a command at the block; returns true on the cycle it is accepted.
  def send(addr: Int, op: Int, mask: Int, v0: Vec[UInt], v1: Vec[UInt],
           scalar: UInt = 0.U): Bool = {
    blk.io.cmd.valid             := true.B
    blk.io.cmd.bits.addr         := addr.U
    blk.io.cmd.bits.cmd.op       := op.U
    blk.io.cmd.bits.cmd.slotMask := mask.U
    blk.io.cmd.bits.cmd.vec(0)   := v0
    blk.io.cmd.bits.cmd.vec(1)   := v1
    blk.io.cmd.bits.cmd.scalar   := scalar
    blk.io.cmd.fire
  }

  // Wait for the (only) outstanding response, capture its vector, move on.
  def awaitVec(dst: Vec[UInt], next: LAState.Type): Unit = {
    blk.io.resp.ready := true.B
    when(blk.io.resp.valid) {
      dst   := blk.io.resp.bits.data
      state := next
    }
  }

  switch(state) {
    is(sIdle) {
      when(io.cfg.fire) {
        cfgReg := io.cfg.bits
        colIdx := 0.U
        state  := sEIssue
      }
    }

    // e = b (.) k
    is(sEIssue) {
      when(send(U_SCALE, VecISA.VEC_VEC_MUL, 3, cfgReg.b, cfgReg.k)) { state := sEWait }
    }
    is(sEWait) { awaitVec(eReg, sZIssue) }

    // z = w (.) v
    is(sZIssue) {
      when(send(U_SCALE, VecISA.VEC_VEC_MUL, 3, cfgReg.w, cfgReg.v)) { state := sZWait }
    }
    is(sZWait) { awaitVec(zReg, sLoadAlpha) }

    // Park the per-timestep vectors in slot 0 of the units that reuse them
    is(sLoadAlpha) {
      when(send(U_SCALE, VecISA.NOP, 1, cfgReg.alpha, zeroVec)) { state := sLoadE }
    }
    is(sLoadE) {
      when(send(U_DOT, VecISA.NOP, 1, eReg, zeroVec)) { state := sLoadK }
    }
    is(sLoadK) {
      when(send(U_SK, VecISA.NOP, 1, cfgReg.k, zeroVec)) { state := sNeedS }
    }

    // ---- per-column loop ----
    is(sNeedS) {
      io.sIn.ready := true.B
      when(io.sIn.fire) {
        sColReg := io.sIn.bits
        state   := sScaleIssue
      }
    }

    // sbar_j = alpha (.) S[:, j]   (mask 2: only slot 1 is written, alpha stays in slot 0)
    is(sScaleIssue) {
      when(send(U_SCALE, VecISA.VEC_VEC_MUL, 2, zeroVec, sColReg)) { state := sScaleWait }
    }
    is(sScaleWait) { awaitVec(sbarReg, sDotIssue) }

    // dot_j = sbar_j . e
    is(sDotIssue) {
      when(send(U_DOT, VecISA.VEC_VEC_DOT, 2, zeroVec, sbarReg)) { state := sDotWait }
    }
    is(sDotWait) {
      blk.io.resp.ready := true.B
      when(blk.io.resp.valid) {
        dotReg := blk.io.resp.bits.data(0)
        state  := sSigma
      }
    }

    // sigma_j = z_j - dot_j  (regular wrapping subtraction)
    is(sSigma) {
      sigmaReg := zReg(colIdx) -% dotReg
      state    := sSkIssue
    }

    // sigma_j * k   (mask 0: nothing loaded, k already in slot 0)
    is(sSkIssue) {
      when(send(U_SK, VecISA.SCALAR_VEC_MUL, 0, zeroVec, zeroVec, sigmaReg)) { state := sSkWait }
    }
    is(sSkWait) { awaitVec(skReg, sUpdIssue) }

    // S_t[:, j] = sbar_j + sigma_j * k
    is(sUpdIssue) {
      when(send(U_UPD, VecISA.VEC_VEC_ADD, 3, sbarReg, skReg)) { state := sUpdWait }
    }
    is(sUpdWait) { awaitVec(updReg, sSend) }

    is(sSend) {
      io.sOut.valid := true.B
      when(io.sOut.fire) {
        when(colIdx === (p.d - 1).U) {
          state := sIdle
        }.otherwise {
          colIdx := colIdx + 1.U
          state  := sNeedS
        }
      }
    }
  }
}