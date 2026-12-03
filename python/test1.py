#!/usr/bin/env python3
"""
Fixed test case for the linear attention update. These are the exact inputs hard-coded in
LinearAttentionFixedSpec.scala. Run it next to linear_attention.py:

    python3 fixed_case.py
"""
import numpy as np
from linear_attention import linear_attention_columns, linear_attention_matrix, vec

W = 32

b     = vec([0, 7, 6, 4])
k     = vec([4, 8, 0, 6])
w     = vec([2, 0, 5, 9])
v     = vec([7, 7, 7, 7])
alpha = vec([5, 1, 8, 4])

# S_{t-1} given as columns, in the order the hardware's sIn streams them (j = 0..d-1)
S_prev_cols = [[5, 3, 1, 9], [7, 6, 4, 8], [5, 4, 4, 2], [0, 5, 8, 0]]
S_prev = np.array(S_prev_cols, dtype=object).T      # S[row, col]

S = linear_attention_columns(S_prev, alpha, b, k, w, v, W)
assert (S == linear_attention_matrix(S_prev, alpha, b, k, w, v, W)).all()


def signed(x, width=W):
    return int(x) - (1 << width) if int(x) >= (1 << (width - 1)) else int(x)


print("inputs")
print("  b     =", list(b))
print("  k     =", list(k))
print("  w     =", list(w))
print("  v     =", list(v))
print("  alpha =", list(alpha))
for j, col in enumerate(S_prev_cols):
    print(f"  S_prev[:,{j}] =", col)

print("expected outputs (what sOut streams), unsigned 32-bit and signed view")
for j in range(len(k)):
    col = [int(S[r, j]) for r in range(len(k))]
    print(f"  S[:,{j}] =", col, "  signed:", [signed(x) for x in col])