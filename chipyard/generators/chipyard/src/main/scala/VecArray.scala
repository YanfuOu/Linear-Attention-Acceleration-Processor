package chipyard.example

import chisel3._
import chisel3.util._

case class VecMatrixParams(
  rows: Int = 16,
  cols: Int = 16,
  unit: VecUnitParams = VecUnitParams()
) {
  require(rows > 0 && cols > 0)
}

class VecMatrix(p: VecMatrixParams) extends Module {
  val io = IO(new Bundle {
    val units = Vec(p.rows, Vec(p.cols, new VecUnitIO(p.unit)))
  })

  // grid(r)(c) is the VecUnit at row r, column c
  val grid = Seq.tabulate(p.rows, p.cols)((r, c) => Module(new VecUnit(p.unit)))

  for (r <- 0 until p.rows; c <- 0 until p.cols) {
    grid(r)(c).io <> io.units(r)(c)
  }
}