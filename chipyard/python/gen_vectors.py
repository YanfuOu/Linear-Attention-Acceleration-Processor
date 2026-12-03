#!/usr/bin/env python3
"""
Random test vectors + golden outputs for the LinearAttention module.

LinearAttentionRandomSpec.scala runs this script, parses stdout and checks the hardware
against the golden S. You can also run it by hand to see what a seed produces.

    python3 gen_vectors.py --seed 42 --n 20 [--d 4] [--width 32] [--max 4294967296]

Output (plain text, whitespace separated, easy to parse from Scala):

    d <d> width <W> n <n> seed <seed>
    case <i>
    b <d ints>
    k <d ints>
    w <d ints>
    v <d ints>
    alpha <d ints>
    sin <j> <d ints>        x d   (S_prev[:, j], the order sIn streams)
    sout <j> <d ints>       x d   (golden S[:, j], unsigned W-bit, the order sOut streams)
    end

Values are drawn uniformly from [0, max). The default max is 2^width, which covers the full
range and forces overflow wrap-around. Use a small --max (e.g. 10) for readable numbers.
"""
import argparse
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from linear_attention import linear_attention_columns, linear_attention_matrix, vec  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--n", type=int, default=20, help="number of test cases")
    ap.add_argument("--d", type=int, default=4)
    ap.add_argument("--width", type=int, default=32)
    ap.add_argument("--max", type=int, default=None, help="exclusive upper bound (default 2^width)")
    args = ap.parse_args()

    d, W = args.d, args.width
    hi = args.max if args.max is not None else (1 << W)
    rng = np.random.default_rng(args.seed)

    def rints(size):
        # rng.integers caps at int64, so build values from Python ints to support hi = 2^32+
        return [int(x) for x in rng.integers(0, hi, size=size, dtype=np.uint64)]

    out = [f"d {d} width {W} n {args.n} seed {args.seed}"]
    for i in range(args.n):
        b, k, w, v, alpha = (vec(rints(d)) for _ in range(5))
        S_prev = np.array([rints(d) for _ in range(d)], dtype=object)  # S[row, col]

        S = linear_attention_columns(S_prev, alpha, b, k, w, v, W)
        assert (S == linear_attention_matrix(S_prev, alpha, b, k, w, v, W)).all(), \
            "matrix form and column form disagree"

        out.append(f"case {i}")
        for name, x in (("b", b), ("k", k), ("w", w), ("v", v), ("alpha", alpha)):
            out.append(name + " " + " ".join(str(int(e)) for e in x))
        for j in range(d):
            out.append(f"sin {j} " + " ".join(str(int(S_prev[r, j])) for r in range(d)))
        for j in range(d):
            out.append(f"sout {j} " + " ".join(str(int(S[r, j])) for r in range(d)))
        out.append("end")

    print("\n".join(out))


if __name__ == "__main__":
    main()
