// SPDX-License-Identifier: GPL-3.0-or-later

// Minimal software NIST P-256 (secp256r1) arithmetic for AppleKeyStore selector 43
// asymmetric reference keys (AKSRefKeyType ecP256 = 4 / ecP256Compact = 5).
//
// Only the operations CryptoTokenKit/akd ask for are implemented: key generation,
// ECDSA signing of an already-computed digest, ECDH shared-secret computation, and
// public-key import (uncompressed, compressed, or 32-byte compact).  Field and scalar
// arithmetic use 4x64-bit Montgomery limbs; scalar multiplication walks all 256 bits.
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

namespace idroid::aks::ec {

struct U256 {
  uint64_t w[4]{};  // little-endian limbs
};

inline bool eq(const U256& a, const U256& b) {
  return a.w[0] == b.w[0] && a.w[1] == b.w[1] && a.w[2] == b.w[2] && a.w[3] == b.w[3];
}

inline bool is_zero(const U256& a) {
  return (a.w[0] | a.w[1] | a.w[2] | a.w[3]) == 0;
}

inline int cmp(const U256& a, const U256& b) {
  for (int i = 3; i >= 0; --i) {
    if (a.w[i] < b.w[i]) return -1;
    if (a.w[i] > b.w[i]) return 1;
  }
  return 0;
}

inline U256 add_raw(const U256& a, const U256& b, bool& carry) {
  U256 r{};
  unsigned __int128 c = 0;
  for (int i = 0; i < 4; ++i) {
    const unsigned __int128 s = static_cast<unsigned __int128>(a.w[i]) + b.w[i] + c;
    r.w[i] = static_cast<uint64_t>(s);
    c = s >> 64;
  }
  carry = c != 0;
  return r;
}

inline U256 sub_raw(const U256& a, const U256& b, bool* borrow = nullptr) {
  U256 r{};
  unsigned __int128 br = 0;
  for (int i = 0; i < 4; ++i) {
    const unsigned __int128 ai = a.w[i];
    const unsigned __int128 bi = static_cast<unsigned __int128>(b.w[i]) + br;
    r.w[i] = static_cast<uint64_t>(ai - bi);
    br = (ai < bi) ? 1 : 0;
  }
  if (borrow) *borrow = br != 0;
  return r;
}

inline uint64_t load_be64(const uint8_t* p) {
  uint64_t v = 0;
  for (int i = 0; i < 8; ++i) v = (v << 8) | p[i];
  return v;
}

inline void store_be64(uint8_t* p, uint64_t v) {
  for (int i = 7; i >= 0; --i) {
    p[i] = static_cast<uint8_t>(v);
    v >>= 8;
  }
}

inline U256 from_be(const uint8_t* p, size_t len) {
  U256 r{};
  uint8_t buf[32]{};
  if (len > 32) {
    std::memcpy(buf, p, 32);
  } else if (len) {
    std::memcpy(buf + (32 - len), p, len);
  }
  r.w[3] = load_be64(buf);
  r.w[2] = load_be64(buf + 8);
  r.w[1] = load_be64(buf + 16);
  r.w[0] = load_be64(buf + 24);
  return r;
}

inline void to_be(const U256& a, uint8_t out[32]) {
  store_be64(out, a.w[3]);
  store_be64(out + 8, a.w[2]);
  store_be64(out + 16, a.w[1]);
  store_be64(out + 24, a.w[0]);
}

struct ModCtx {
  U256 m{};
  uint64_t n0inv = 0;  // -m^{-1} mod 2^64
  U256 r2{};           // 2^512 mod m
  U256 one_m{};        // 2^256 mod m (Montgomery representation of 1)
};

inline U256 mod_add_plain(const ModCtx& c, const U256& a, const U256& b) {
  bool carry = false;
  U256 s = add_raw(a, b, carry);
  if (carry || cmp(s, c.m) >= 0) s = sub_raw(s, c.m);
  return s;
}

inline void mod_init(ModCtx& c, const U256& m) {
  c.m = m;
  uint64_t inv = 1;
  for (int i = 0; i < 6; ++i) inv *= 2 - m.w[0] * inv;
  c.n0inv = 0 - inv;
  U256 x{};
  x.w[0] = 1;
  for (int i = 0; i < 256; ++i) x = mod_add_plain(c, x, x);
  c.one_m = x;
  for (int i = 0; i < 256; ++i) x = mod_add_plain(c, x, x);
  c.r2 = x;
}

inline U256 mont_mul(const ModCtx& c, const U256& a, const U256& b) {
  uint64_t t[10]{};
  for (int i = 0; i < 4; ++i) {
    uint64_t carry = 0;
    for (int j = 0; j < 4; ++j) {
      const unsigned __int128 uv =
          static_cast<unsigned __int128>(a.w[j]) * b.w[i] + t[i + j] + carry;
      t[i + j] = static_cast<uint64_t>(uv);
      carry = static_cast<uint64_t>(uv >> 64);
    }
    int k = i + 4;
    while (carry) {
      const unsigned __int128 uv = static_cast<unsigned __int128>(t[k]) + carry;
      t[k] = static_cast<uint64_t>(uv);
      carry = static_cast<uint64_t>(uv >> 64);
      ++k;
    }
  }
  for (int i = 0; i < 4; ++i) {
    const uint64_t mi = t[i] * c.n0inv;
    uint64_t carry = 0;
    for (int j = 0; j < 4; ++j) {
      const unsigned __int128 uv =
          static_cast<unsigned __int128>(mi) * c.m.w[j] + t[i + j] + carry;
      t[i + j] = static_cast<uint64_t>(uv);
      carry = static_cast<uint64_t>(uv >> 64);
    }
    int k = i + 4;
    while (carry) {
      const unsigned __int128 uv = static_cast<unsigned __int128>(t[k]) + carry;
      t[k] = static_cast<uint64_t>(uv);
      carry = static_cast<uint64_t>(uv >> 64);
      ++k;
    }
  }
  U256 r{{t[4], t[5], t[6], t[7]}};
  if (t[8] != 0 || cmp(r, c.m) >= 0) r = sub_raw(r, c.m);
  return r;
}

inline U256 to_mont(const ModCtx& c, const U256& a) { return mont_mul(c, a, c.r2); }

inline U256 from_mont(const ModCtx& c, const U256& a) {
  U256 one{};
  one.w[0] = 1;
  return mont_mul(c, a, one);
}

inline U256 mont_pow(const ModCtx& c, const U256& base, const U256& exp) {
  U256 r = c.one_m;
  bool started = false;
  for (int i = 255; i >= 0; --i) {
    if (started) r = mont_mul(c, r, r);
    if ((exp.w[i >> 6] >> (i & 63)) & 1) {
      r = started ? mont_mul(c, r, base) : base;
      started = true;
    }
  }
  return r;
}

struct Fp {
  ModCtx p;
  U256 p_minus_2{};
  U256 a_m{};  // -3 in Montgomery form
  U256 b_m{};
  U256 gx_m{};
  U256 gy_m{};

  void init() {
    static constexpr uint64_t kP[4] = {0xffffffffffffffffULL, 0x00000000ffffffffULL,
                                       0x0000000000000000ULL, 0xffffffff00000001ULL};
    static constexpr uint64_t kA[4] = {0xfffffffffffffffcULL, 0x00000000ffffffffULL,
                                       0x0000000000000000ULL, 0xffffffff00000001ULL};
    static constexpr uint64_t kB[4] = {0x3bce3c3e27d2604bULL, 0x651d06b0cc53b0f6ULL,
                                       0xb3ebbd55769886bcULL, 0x5ac635d8aa3a93e7ULL};
    static constexpr uint64_t kGx[4] = {0xf4a13945d898c296ULL, 0x77037d812deb33a0ULL,
                                        0xf8bce6e563a440f2ULL, 0x6b17d1f2e12c4247ULL};
    static constexpr uint64_t kGy[4] = {0xcbb6406837bf51f5ULL, 0x2bce33576b315eceULL,
                                        0x8ee7eb4a7c0f9e16ULL, 0x4fe342e2fe1a7f9bULL};
    U256 pm{};
    std::memcpy(pm.w, kP, sizeof kP);
    mod_init(p, pm);
    p_minus_2 = sub_raw(pm, U256{{2, 0, 0, 0}});
    const U256 am = to_mont(p, U256{{kA[0], kA[1], kA[2], kA[3]}});
    a_m = am;
    b_m = to_mont(p, U256{{kB[0], kB[1], kB[2], kB[3]}});
    gx_m = to_mont(p, U256{{kGx[0], kGx[1], kGx[2], kGx[3]}});
    gy_m = to_mont(p, U256{{kGy[0], kGy[1], kGy[2], kGy[3]}});
  }

  U256 add(const U256& x, const U256& y) const { return mod_add_plain(p, x, y); }
  U256 sub(const U256& x, const U256& y) const {
    if (cmp(x, y) >= 0) return sub_raw(x, y);
    bool carry = false;
    return add_raw(sub_raw(x, y), p.m, carry);
  }
  U256 mul(const U256& x, const U256& y) const { return mont_mul(p, x, y); }
  U256 sqr(const U256& x) const { return mont_mul(p, x, x); }
  U256 inv(const U256& x) const { return mont_pow(p, x, p_minus_2); }
  U256 from_normal(const U256& x) const { return to_mont(p, x); }
  U256 to_normal(const U256& x) const { return from_mont(p, x); }
};

struct JacPoint {
  U256 x{}, y{}, z{};
  bool inf = true;
};

inline void point_double(const Fp& f, const JacPoint& P, JacPoint& R) {
  if (P.inf || is_zero(P.z)) {
    R.inf = true;
    return;
  }
  // dbl-2001-b for a = -3 in Jacobian coordinates.
  const U256 delta = f.sqr(P.z);
  const U256 gamma = f.sqr(P.y);
  const U256 beta = f.mul(P.x, gamma);
  const U256 xmd = f.sub(P.x, delta);
  const U256 xpd = f.add(P.x, delta);
  const U256 alpha = f.add(f.add(f.mul(xmd, xpd), f.mul(xmd, xpd)), f.mul(xmd, xpd));
  const U256 beta2 = f.add(beta, beta);
  const U256 beta4 = f.add(beta2, beta2);
  const U256 beta8 = f.add(beta4, beta4);
  const U256 X3 = f.sub(f.sqr(alpha), beta8);
  const U256 gamma2 = f.sqr(gamma);
  const U256 g2 = f.add(gamma2, gamma2);
  const U256 g4 = f.add(g2, g2);
  const U256 g8 = f.add(g4, g4);
  const U256 Y3 = f.sub(f.mul(alpha, f.sub(beta4, X3)), g8);
  const U256 ypz = f.add(P.y, P.z);
  const U256 Z3 = f.sub(f.sub(f.sqr(ypz), gamma), delta);
  R = JacPoint{X3, Y3, Z3, false};
}

inline void point_add(const Fp& f, const JacPoint& P, const JacPoint& Q, JacPoint& R) {
  if (P.inf) {
    R = Q;
    return;
  }
  if (Q.inf) {
    R = P;
    return;
  }
  const U256 z1z1 = f.sqr(P.z);
  const U256 z2z2 = f.sqr(Q.z);
  const U256 u1 = f.mul(P.x, z2z2);
  const U256 u2 = f.mul(Q.x, z1z1);
  const U256 s1 = f.mul(f.mul(P.y, Q.z), z2z2);
  const U256 s2 = f.mul(f.mul(Q.y, P.z), z1z1);
  if (eq(u1, u2)) {
    if (eq(s1, s2))
      point_double(f, P, R);
    else
      R.inf = true;
    return;
  }
  const U256 H = f.sub(u2, u1);
  const U256 rr = f.sub(s2, s1);
  const U256 H2 = f.sqr(H);
  const U256 H3 = f.mul(H, H2);
  const U256 V = f.mul(u1, H2);
  const U256 X3 = f.sub(f.sub(f.sub(f.sqr(rr), H3), V), V);
  const U256 Y3 = f.sub(f.mul(rr, f.sub(V, X3)), f.mul(s1, H3));
  const U256 Z3 = f.mul(f.mul(H, P.z), Q.z);
  R = JacPoint{X3, Y3, Z3, false};
}

inline void point_mul(const Fp& f, const JacPoint& base, const U256& k, JacPoint& out) {
  JacPoint r{};
  r.inf = true;
  for (int i = 255; i >= 0; --i) {
    JacPoint d{};
    point_double(f, r, d);
    r = d;
    if ((k.w[i >> 6] >> (i & 63)) & 1) {
      point_add(f, r, base, d);
      r = d;
    }
  }
  out = r;
}

inline bool to_affine(const Fp& f, const JacPoint& P, U256& xm, U256& ym) {
  if (P.inf || is_zero(P.z)) return false;
  const U256 zi = f.inv(P.z);
  const U256 zi2 = f.sqr(zi);
  const U256 zi3 = f.mul(zi2, zi);
  xm = f.mul(P.x, zi2);
  ym = f.mul(P.y, zi3);
  return true;
}

inline bool on_curve_affine(const Fp& f, const U256& xm, const U256& ym) {
  const U256 lhs = f.sqr(ym);
  const U256 x2 = f.sqr(xm);
  const U256 x3 = f.mul(x2, xm);
  const U256 ax = f.mul(f.a_m, xm);
  const U256 rhs = f.add(f.add(x3, ax), f.b_m);
  return eq(lhs, rhs);
}

struct ScalarCtx {
  ModCtx c;
  U256 n_minus_2{};

  void init() {
    static constexpr uint64_t kN[4] = {0xf3b9cac2fc632551ULL, 0xbce6faada7179e84ULL,
                                       0xffffffffffffffffULL, 0xffffffff00000000ULL};
    U256 nm{};
    std::memcpy(nm.w, kN, sizeof kN);
    mod_init(c, nm);
    n_minus_2 = sub_raw(nm, U256{{2, 0, 0, 0}});
  }
  U256 add(const U256& a, const U256& b) const { return mod_add_plain(c, a, b); }
  U256 sub(const U256& a, const U256& b) const {
    if (cmp(a, b) >= 0) return sub_raw(a, b);
    bool carry = false;
    return add_raw(sub_raw(a, b), c.m, carry);
  }
  U256 mul(const U256& a, const U256& b) const {
    return from_mont(c, mont_mul(c, to_mont(c, a), to_mont(c, b)));
  }
  U256 inv(const U256& a) const {
    return from_mont(c, mont_pow(c, to_mont(c, a), n_minus_2));
  }
};

// Normalizes a big-endian random value into [1, n-1].
inline bool random_scalar(const U256& n, bool (*rng)(uint8_t*, size_t), U256& out) {
  for (int attempt = 0; attempt < 16; ++attempt) {
    uint8_t buf[32];
    if (!rng(buf, sizeof buf)) return false;
    U256 v = from_be(buf, 32);
    if (cmp(v, n) >= 0) v = sub_raw(v, n);
    if (!is_zero(v)) {
      out = v;
      return true;
    }
  }
  return false;
}

inline bool decode_peer_point(const Fp& f, const uint8_t* pub, size_t len, U256& xm, U256& ym) {
  U256 x{};
  if (len == 65 && pub[0] == 0x04) {
    x = from_be(pub + 1, 32);
    const U256 y = from_be(pub + 33, 32);
    if (cmp(x, f.p.m) >= 0 || cmp(y, f.p.m) >= 0) return false;
    xm = f.from_normal(x);
    ym = f.from_normal(y);
    return on_curve_affine(f, xm, ym);
  }
  if (len == 33 && (pub[0] == 0x02 || pub[0] == 0x03)) {
    x = from_be(pub + 1, 32);
    if (cmp(x, f.p.m) >= 0) return false;
    xm = f.from_normal(x);
  } else if (len == 32) {
    x = from_be(pub, 32);
    if (cmp(x, f.p.m) >= 0) return false;
    xm = f.from_normal(x);
  } else {
    return false;
  }
  const U256 x2 = f.sqr(xm);
  const U256 x3 = f.mul(x2, xm);
  const U256 ax = f.mul(f.a_m, xm);
  const U256 rhs = f.add(f.add(x3, ax), f.b_m);
  // p % 4 == 3, so sqrt(rhs) = rhs^((p+1)/4).
  U256 exp{};
  bool carry = false;
  const U256 p_plus_1 = add_raw(f.p.m, U256{{1, 0, 0, 0}}, carry);
  // p+1 overflows 2^256? p = 2^256 - ...; p+1 still < 2^256, no carry.
  (void)carry;
  U256 shifted = p_plus_1;
  for (int i = 0; i < 2; ++i) {
    uint64_t c = 0;
    for (int j = 3; j >= 0; --j) {
      const uint64_t next = shifted.w[j] & 1ULL;
      shifted.w[j] = (shifted.w[j] >> 1) | (c << 63);
      c = next;
    }
  }
  exp = shifted;
  // root = rhs^((p+1)/4) in Montgomery form.
  U256 root{};
  {
    U256 r = f.p.one_m;
    bool started = false;
    for (int i = 255; i >= 0; --i) {
      if (started) r = f.sqr(r);
      if ((exp.w[i >> 6] >> (i & 63)) & 1) {
        r = started ? f.mul(r, rhs) : rhs;
        started = true;
      }
    }
    root = r;
  }
  if (!eq(f.sqr(root), rhs)) return false;
  U256 y = root;
  const bool want_odd = (len == 33) ? (pub[0] == 0x03) : false;  // compact form uses even y
  const U256 y_norm = f.to_normal(y);
  const bool odd = (y_norm.w[0] & 1ULL) != 0;
  if (odd != want_odd) y = f.sub(U256{}, y);
  ym = y;
  return true;
}

inline U256 p256_order() {
  return U256{{0xf3b9cac2fc632551ULL, 0xbce6faada7179e84ULL, 0xffffffffffffffffULL,
               0xffffffff00000000ULL}};
}

inline bool public_key_from_scalar(const Fp& f, const U256& d, uint8_t pub65[65]) {
  if (is_zero(d)) return false;
  JacPoint g{};
  g.x = f.gx_m;
  g.y = f.gy_m;
  g.z = f.p.one_m;
  g.inf = false;
  JacPoint Q{};
  point_mul(f, g, d, Q);
  U256 xm{}, ym{};
  if (!to_affine(f, Q, xm, ym)) return false;
  pub65[0] = 0x04;
  to_be(f.to_normal(xm), pub65 + 1);
  to_be(f.to_normal(ym), pub65 + 33);
  return true;
}

// Expands an uncompressed, compressed or compact (32-byte x-only, even y) public point into
// the 65-byte uncompressed form.
inline bool expand_public_key(const Fp& f, const uint8_t* pub, size_t len, uint8_t pub65[65]) {
  U256 xm{}, ym{};
  if (!decode_peer_point(f, pub, len, xm, ym)) return false;
  pub65[0] = 0x04;
  to_be(f.to_normal(xm), pub65 + 1);
  to_be(f.to_normal(ym), pub65 + 33);
  return true;
}

inline bool keygen(const U256& n, Fp& f, bool (*rng)(uint8_t*, size_t), U256& d, uint8_t pub65[65]) {
  for (int attempt = 0; attempt < 8; ++attempt) {
    if (!random_scalar(n, rng, d)) return false;
    if (!public_key_from_scalar(f, d, pub65)) continue;
    // Apple's compact EC public key is x-only with an implicit even-y prefix (0x02).  Normalize
    // the key pair so the stored scalar's public point has even y, keeping signatures consistent
    // with the public key exposed to user space.
    if (pub65[64] & 1) {
      d = sub_raw(n, d);
      if (!public_key_from_scalar(f, d, pub65)) continue;
    }
    return true;
  }
  return false;
}

// Signs a digest (not a message) with ECDSA P-256/SHA-256-sized input; returns DER SEQUENCE{r,s}.
inline bool sign_digest(const U256& n, const Fp& f, const U256& d, const uint8_t* digest,
                        size_t digest_len, bool (*rng)(uint8_t*, size_t), std::vector<uint8_t>& der) {
  ScalarCtx sc;
  sc.init();
  const U256 z = [&] {
    U256 v = from_be(digest, digest_len > 32 ? 32 : digest_len);
    if (cmp(v, sc.c.m) >= 0) v = sub_raw(v, sc.c.m);
    return v;
  }();
  JacPoint g{};
  g.x = f.gx_m;
  g.y = f.gy_m;
  g.z = f.p.one_m;
  g.inf = false;
  for (int attempt = 0; attempt < 16; ++attempt) {
    U256 k;
    if (!random_scalar(n, rng, k)) return false;
    JacPoint Q{};
    point_mul(f, g, k, Q);
    U256 xm{}, ym{};
    if (!to_affine(f, Q, xm, ym)) continue;
    U256 r = f.to_normal(xm);
    if (cmp(r, sc.c.m) >= 0) r = sub_raw(r, sc.c.m);
    if (is_zero(r)) continue;
    U256 kinv = sc.inv(k);
    const U256 rd = sc.mul(r, d);
    const U256 sum = sc.add(z, rd);
    U256 s = sc.mul(kinv, sum);
    if (is_zero(s)) continue;
    auto enc_int = [](const U256& v, std::vector<uint8_t>& out) {
      uint8_t buf[32];
      to_be(v, buf);
      size_t off = 0;
      while (off < 31 && buf[off] == 0) ++off;
      const size_t len = 32 - off;
      const bool neg = (buf[off] & 0x80) != 0;
      out.push_back(0x02);
      out.push_back(static_cast<uint8_t>(len + (neg ? 1 : 0)));
      if (neg) out.push_back(0);
      out.insert(out.end(), buf + off, buf + 32);
    };
    std::vector<uint8_t> body;
    enc_int(r, body);
    enc_int(s, body);
    der.clear();
    der.push_back(0x30);
    if (body.size() < 128) {
      der.push_back(static_cast<uint8_t>(body.size()));
    } else {
      der.push_back(0x81);
      der.push_back(static_cast<uint8_t>(body.size()));
    }
    der.insert(der.end(), body.begin(), body.end());
    return true;
  }
  return false;
}

inline bool ecdh(const Fp& f, const U256& d, const uint8_t* peer, size_t peer_len, uint8_t out[32]) {
  U256 pxm{}, pym{};
  if (!decode_peer_point(f, peer, peer_len, pxm, pym)) return false;
  JacPoint Q{};
  Q.x = pxm;
  Q.y = pym;
  Q.z = f.p.one_m;
  Q.inf = false;
  JacPoint R{};
  point_mul(f, Q, d, R);
  U256 xm{}, ym{};
  if (!to_affine(f, R, xm, ym)) return false;
  to_be(f.to_normal(xm), out);
  return true;
}

// ECDSA verification (used by host tests and for optional self-checks).
inline bool verify_digest(const Fp& f, const U256& n, const uint8_t pub65[65], const uint8_t* digest,
                          size_t digest_len, const std::vector<uint8_t>& der) {
  if (pub65[0] != 0x04 || der.size() < 8) return false;
  const U256 n_minus_2_exp = sub_raw(n, U256{{2, 0, 0, 0}});
  auto read_int = [&](size_t& at, U256& v) -> bool {
    if (at + 2 > der.size() || der[at] != 0x02) return false;
    size_t len = der[at + 1];
    at += 2;
    if (len & 0x80) return false;
    if (!len || at + len > der.size()) return false;
    if (len > 32 && der[at] == 0) {
      ++at;
      --len;
    }
    if (len > 32) return false;
    v = from_be(der.data() + at, len);
    at += len;
    return true;
  };
  if (der[0] != 0x30) return false;
  size_t len = der[1];
  size_t at = 2;
  if (len == 0x81) {
    len = der[2];
    at = 3;
  }
  if (at + len != der.size()) return false;
  U256 r{}, s{};
  if (!read_int(at, r) || !read_int(at, s) || at != der.size()) return false;
  if (is_zero(r) || is_zero(s) || cmp(r, n) >= 0 || cmp(s, n) >= 0) return false;
  ScalarCtx sc;
  sc.init();
  const U256 z0 = from_be(digest, digest_len > 32 ? 32 : digest_len);
  const U256 z = cmp(z0, n) >= 0 ? sub_raw(z0, n) : z0;
  const U256 w = sc.inv(s);
  const U256 u1 = sc.mul(z, w);
  const U256 u2 = sc.mul(r, w);
  JacPoint G{};
  G.x = f.gx_m;
  G.y = f.gy_m;
  G.z = f.p.one_m;
  G.inf = false;
  U256 qx{}, qy{};
  if (!decode_peer_point(f, pub65, 65, qx, qy)) return false;
  JacPoint Q{qx, qy, f.p.one_m, false};
  JacPoint A{}, B{};
  point_mul(f, G, u1, A);
  point_mul(f, Q, u2, B);
  JacPoint R{};
  point_add(f, A, B, R);
  U256 xm{}, ym{};
  if (!to_affine(f, R, xm, ym)) return false;
  U256 v = f.to_normal(xm);
  if (cmp(v, n) >= 0) v = sub_raw(v, n);
  return eq(v, r);
}

}  // namespace idroid::aks::ec
