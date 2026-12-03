package chipyard.example

import chisel3._
import chisel3.util._

// Quadtree address: 2 bits per level, MSB pair selects the quadrant at this level.
object QuadAddr {
  def bits(level: Int): Int = math.max(1, 2 * level)   // level 0 (a single unit) has a dummy 1-bit addr
  // (row, col) inside a block of 2^level x 2^level units -> quadtree address
  def of(row: Int, col: Int, level: Int): Int =
    (level - 1 to 0 by -1).foldLeft(0) { (acc, b) =>
      (acc << 2) | (((row >> b) & 1) << 1) | ((col >> b) & 1)
    }
}

class BlockCmd(p: VecUnitParams, level: Int) extends Bundle {
  val addr = UInt(QuadAddr.bits(level).W)   // which unit in this block is targeted
  val cmd  = new VecUnitCmd(p)
}

class BlockResp(p: VecUnitParams, level: Int) extends Bundle {
  val addr = UInt(QuadAddr.bits(level).W)   // which unit in this block produced the result
  val data = Vec(p.d, UInt(p.elemWidth.W))
}

class BlockIO(p: VecUnitParams, level: Int) extends Bundle {
  val cmd  = Flipped(Decoupled(new BlockCmd(p, level)))
  val resp = Decoupled(new BlockResp(p, level))
}

// Level 0: a VecUnit behind the same interface as a block
class LeafUnit(p: VecUnitParams) extends Module {
  val io = IO(new BlockIO(p, 0))
  val u  = Module(new VecUnit(p))

  u.io.in.valid := io.cmd.valid
  u.io.in.bits  := io.cmd.bits.cmd
  io.cmd.ready  := u.io.in.ready

  io.resp.valid     := u.io.out.valid
  io.resp.bits.addr := 0.U
  io.resp.bits.data := u.io.out.bits
  u.io.out.ready    := io.resp.ready
}

// Level L >= 1: a 2x2 block of level L-1 children plus the controller that handles its I/O
class VecBlock(p: VecUnitParams, level: Int) extends Module {
  require(level >= 1)
  val io = IO(new BlockIO(p, level))

  val abits          = QuadAddr.bits(level)
  val childAddrBits  = abits - 2                       // 0 when the children are units

  val children = Seq.fill(4)(
    if (level == 1) Module(new LeafUnit(p)).io
    else            Module(new VecBlock(p, level - 1)).io
  )

  // ---- Controller: command routing ----
  val quad = io.cmd.bits.addr(abits - 1, abits - 2)    // top 2 bits pick the child
  for (i <- 0 until 4) {
    val c = children(i)
    c.cmd.valid     := io.cmd.valid && quad === i.U
    c.cmd.bits.cmd  := io.cmd.bits.cmd
    c.cmd.bits.addr := (if (childAddrBits > 0) io.cmd.bits.addr(childAddrBits - 1, 0) else 0.U)
  }
  io.cmd.ready := VecInit(children.map(_.cmd.ready))(quad)

  // ---- Controller: response merging (round-robin among children) ----
  val arb = Module(new RRArbiter(new BlockResp(p, level), 4))
  for (i <- 0 until 4) {
    val c = children(i)
    arb.io.in(i).valid     := c.resp.valid
    c.resp.ready           := arb.io.in(i).ready
    arb.io.in(i).bits.data := c.resp.bits.data
    arb.io.in(i).bits.addr :=
      (if (childAddrBits > 0) Cat(i.U(2.W), c.resp.bits.addr(childAddrBits - 1, 0)) else i.U(2.W))
  }
  io.resp <> arb.io.out
}