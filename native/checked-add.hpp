#pragma once
#include <cstdint>

/** Writes a + b to sum and returns true; returns false and leaves sum untouched when the result would exceed UINT64_MAX. */
inline bool checked_add_u64(uint64_t a, uint64_t b, uint64_t &sum) {
    if (b > UINT64_MAX - a) return false;
    sum = a + b;
    return true;
}
