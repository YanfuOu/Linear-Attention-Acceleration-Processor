#!/usr/bin/env python3
"""
Reference model for the linear attention state update.

    e = b (.) k            z = w (.) v
    S_bar = diag(alpha) @ S_prev
    sigma = z - S_bar^T e
    S     = S_bar + k sigma^T

Two implementations that must agree:
  * linear_attention_matrix  : straight from the equations
  * linear_attention_columns : column by column, the same dataflow the hardware uses
                               (sbar_j = alpha*S[:,j]; dot_j = sbar_j.e; sigma_j = z_j - dot_j;
                                S[:,j] = sbar_j + sigma_j*k)

Arithmetic is exact integer arithmetic wrapped to WIDTH bits, like the VecUnits.
Matrices are indexed S[row, col]; "column j" is S[:, j].

Usage:  python3 linear_attention.py [--d 4] [--width 32] [--seed 1] [--steps 2]
"""
import argparse
import numpy as np


def wrap(x, width):
    """Wrap to unsigned `width` bits (what the hardware does on overflow)."""
    return x % (1 << width)


def vec(xs):
    # object dtype = Python ints, so nothing overflows before we wrap
    return np.array(xs, dtype=object)


def linear_attention_matrix(S_prev, alpha, b, k, w, v, width=32):
    e = b * k
    z = w * v
    S_bar = np.diag(alpha) @ S_prev            # D_t S_{t-1}
    sigma = z - S_bar.T @ e                    # z_t - S_bar^T e_t
    S = S_bar + np.outer(k, sigma)             # S_bar + k sigma^T
    return wrap(S, width)


def linear_attention_columns(S_prev, alpha, b, k, w, v, width=32, trace=False):
    d = len(k)
    e = b * k
    z = w * v
    S = np.empty_like(S_prev)
    for j in range(d):
        sbar = alpha * S_prev[:, j]            # unit 0: VEC_VEC_MUL
        dot = sbar @ e                         # unit 1: VEC_VEC_DOT
        sigma_j = z[j] - dot                   # scalar subtract (in the sequencer)
        sk = sigma_j * k                       # unit 2: SCALAR_VEC_MUL
        S[:, j] = sbar + sk                    # unit 3: VEC_VEC_ADD
        if trace and j == 0:
            print("  e        =", list(wrap(e, width)))
            print("  z        =", list(wrap(z, width)))
            print("  sbar_0   =", list(wrap(sbar, width)))
            print("  dot_0    =", wrap(dot, width))
            print("  sigma_0  =", wrap(sigma_j, width))
            print("  sk_0     =", list(wrap(sk, width)))
            print("  S[:,0]   =", list(wrap(S[:, 0], width)))
    return wrap(S, width)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--d", type=int, default=4)
    ap.add_argument("--width", type=int, default=32)
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--steps", type=int, default=2)
    args = ap.parse_args()

    rng = np.random.default_rng(args.seed)
    d, W = args.d, args.width

    def rv():
        return vec(rng.integers(0, 10, size=d).tolist())

    S_prev = np.array(rng.integers(0, 10, size=(d, d)).tolist(), dtype=object)

    for step in range(args.steps):
        b, k, w, v, alpha = rv(), rv(), rv(), rv(), rv()
        print(f"step {step}")
        print("  b =", list(b), " k =", list(k), " w =", list(w), " v =", list(v), " alpha =", list(alpha))
        print("  S_prev (rows):")
        for r in range(d):
            print("   ", list(S_prev[r]))

        S_m = linear_attention_matrix(S_prev, alpha, b, k, w, v, W)
        S_c = linear_attention_columns(S_prev, alpha, b, k, w, v, W, trace=True)
        assert (S_m == S_c).all(), "matrix form and column form disagree"

        print("  S (rows):")
        for r in range(d):
            print("   ", list(S_m[r]))
        print("  columns (what sOut streams, j = 0..d-1):")
        for j in range(d):
            print(f"    S[:,{j}] =", list(S_m[:, j]))

        S_prev = S_m                           # carry the state to the next timestep

    print("OK: matrix form == column-by-column form")


if __name__ == "__main__":
    main()