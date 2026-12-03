package chipyard.example

import chisel3._
import chisel3.util._

case class VecArrayParams(
  m: Int = 4,  // rows
  n: Int = 4,  // columns
  unit: VecUnitParams = VecUnitParams()
) {
  require(n > 0 && m > 0)
}

class VecArray(p: VecArrayParams) extends Module {
  // One independent VecUnitIO per lane (directions carry over from VecUnitIO)
  val io = IO(new Bundle {
    val lanes = Vec(p.n, new VecUnitIO(p.unit))
  })

  val units = Seq.fill(p.n)(Module(new VecUnit(p.unit)))

  for (i <- 0 until p.n) {
    units(i).io <> io.lanes(i)
  }
}