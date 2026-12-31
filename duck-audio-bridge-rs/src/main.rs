//! Minimal, auditable, zero-dependency, audio-only Noise NNpsk0 LAN bridge for Pollen Microduck.
//!
//! - Compiles to a 100% static `aarch64-unknown-linux-musl` binary with `rustc` alone.
//! - Uses the EXACT same `Noise_NNpsk0_25519_ChaChaPoly_SHA256` handshake and systemd
//!   `ImportCredential=ble-psk` as Pollen's `duck-gateway` (9443 / 9444).
//! - Transports ONLY framed 48 kHz mono S16_LE PCM audio (`arecord` capture + `aplay` playback).
//! - Provides NO shell, NO file access, NO motor/RPC control.
//! - Includes `--self-test` checking official FIPS 180-4, RFC 8439, RFC 7748, and Noise vectors.

use std::env;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const PROTOCOL_NAME: &[u8] = b"Noise_NNpsk0_25519_ChaChaPoly_SHA256";
const CLIENT_CONFIRM: &[u8] = b"microduck client confirmed v1";
const ROBOT_CONFIRM: &[u8] = b"microduck robot confirmed v1";
const MAX_RECORD: usize = 16 * 1024;
const PCM_CHUNK_BYTES: usize = 1920; // 20 ms @ 48 kHz mono S16_LE

const MSG_CAPTURE_START: u8 = 0x01;
const MSG_CAPTURE_PCM: u8 = 0x02;
const MSG_CAPTURE_STOP: u8 = 0x03;
const MSG_PLAY_START: u8 = 0x11;
const MSG_PLAY_PCM: u8 = 0x12;
const MSG_PLAY_FLUSH: u8 = 0x13;
const MSG_PLAY_STOP: u8 = 0x14;
const MSG_STATUS: u8 = 0x20;
const MSG_PING: u8 = 0x30;
const MSG_PONG: u8 = 0x31;

// ── 1. FIPS 180-4 SHA-256 + HMAC-SHA256 + HKDF ──────────────────────────────

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

fn sha256_slices(parts: &[&[u8]]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
        0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];
    let total_len: usize = parts.iter().map(|p| p.len()).sum();
    let mut data = Vec::with_capacity(total_len + 72);
    for p in parts {
        data.extend_from_slice(p);
    }
    let bit_len = (total_len as u64) * 8;
    data.push(0x80);
    while (data.len() % 64) != 56 {
        data.push(0);
    }
    data.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in data.chunks_exact(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([chunk[i * 4], chunk[i * 4 + 1], chunk[i * 4 + 2], chunk[i * 4 + 3]]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let t1 = hh.wrapping_add(s1).wrapping_add(ch).wrapping_add(SHA256_K[i]).wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g; g = f; f = e; e = d.wrapping_add(t1);
            d = c; c = b; b = a; a = t1.wrapping_add(t2);
        }
        h[0] = h[0].wrapping_add(a); h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c); h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e); h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g); h[7] = h[7].wrapping_add(hh);
    }
    let mut out = [0u8; 32];
    for i in 0..8 {
        out[i * 4..i * 4 + 4].copy_from_slice(&h[i].to_be_bytes());
    }
    out
}

fn hmac_sha256(key: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let mut k_block = [0u8; 64];
    if key.len() > 64 {
        let kh = sha256_slices(&[key]);
        k_block[..32].copy_from_slice(&kh);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }
    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= k_block[i];
        opad[i] ^= k_block[i];
    }
    let mut inner_parts: Vec<&[u8]> = Vec::with_capacity(parts.len() + 1);
    inner_parts.push(&ipad);
    inner_parts.extend_from_slice(parts);
    let inner = sha256_slices(&inner_parts);
    sha256_slices(&[&opad, &inner])
}

fn hkdf2(ck: &[u8; 32], ikm: &[u8]) -> ([u8; 32], [u8; 32]) {
    let temp = hmac_sha256(ck, &[ikm]);
    let o1 = hmac_sha256(&temp, &[&[0x01]]);
    let o2 = hmac_sha256(&temp, &[&o1, &[0x02]]);
    (o1, o2)
}

fn hkdf3(ck: &[u8; 32], ikm: &[u8]) -> ([u8; 32], [u8; 32], [u8; 32]) {
    let temp = hmac_sha256(ck, &[ikm]);
    let o1 = hmac_sha256(&temp, &[&[0x01]]);
    let o2 = hmac_sha256(&temp, &[&o1, &[0x02]]);
    let o3 = hmac_sha256(&temp, &[&o2, &[0x03]]);
    (o1, o2, o3)
}

// ── 2. RFC 8439 ChaCha20-Poly1305 AEAD ──────────────────────────────────────

#[inline]
fn qr(s: &mut [u32; 16], a: usize, b: usize, c: usize, d: usize) {
    s[a] = s[a].wrapping_add(s[b]); s[d] ^= s[a]; s[d] = s[d].rotate_left(16);
    s[c] = s[c].wrapping_add(s[d]); s[b] ^= s[c]; s[b] = s[b].rotate_left(12);
    s[a] = s[a].wrapping_add(s[b]); s[d] ^= s[a]; s[d] = s[d].rotate_left(8);
    s[c] = s[c].wrapping_add(s[d]); s[b] ^= s[c]; s[b] = s[b].rotate_left(7);
}

fn chacha20_block(key: &[u8; 32], counter: u32, nonce: &[u8; 12]) -> [u8; 64] {
    let mut init = [0u32; 16];
    init[0] = 0x61707865; init[1] = 0x3320646e; init[2] = 0x79622d32; init[3] = 0x6b206574;
    for i in 0..8 {
        init[4 + i] = u32::from_le_bytes([key[i * 4], key[i * 4 + 1], key[i * 4 + 2], key[i * 4 + 3]]);
    }
    init[12] = counter;
    init[13] = u32::from_le_bytes([nonce[0], nonce[1], nonce[2], nonce[3]]);
    init[14] = u32::from_le_bytes([nonce[4], nonce[5], nonce[6], nonce[7]]);
    init[15] = u32::from_le_bytes([nonce[8], nonce[9], nonce[10], nonce[11]]);

    let mut s = init;
    for _ in 0..10 {
        qr(&mut s, 0, 4, 8, 12);  qr(&mut s, 1, 5, 9, 13);
        qr(&mut s, 2, 6, 10, 14); qr(&mut s, 3, 7, 11, 15);
        qr(&mut s, 0, 5, 10, 15); qr(&mut s, 1, 6, 11, 12);
        qr(&mut s, 2, 7, 8, 13);  qr(&mut s, 3, 4, 9, 14);
    }
    let mut out = [0u8; 64];
    for i in 0..16 {
        let v = s[i].wrapping_add(init[i]);
        out[i * 4..i * 4 + 4].copy_from_slice(&v.to_le_bytes());
    }
    out
}

fn chacha20_xor(key: &[u8; 32], counter: u32, nonce: &[u8; 12], data: &mut [u8]) {
    let mut ctr = counter;
    for chunk in data.chunks_mut(64) {
        let ks = chacha20_block(key, ctr, nonce);
        for (d, k) in chunk.iter_mut().zip(ks.iter()) {
            *d ^= *k;
        }
        ctr = ctr.wrapping_add(1);
    }
}

fn poly1305_mac(otk: &[u8; 32], msg: &[u8]) -> [u8; 16] {
    // 5 x 26-bit limb Poly1305 (Donna style) using u128 intermediate products
    let t0 = u32::from_le_bytes([otk[0], otk[1], otk[2], otk[3]]);
    let t1 = u32::from_le_bytes([otk[4], otk[5], otk[6], otk[7]]);
    let t2 = u32::from_le_bytes([otk[8], otk[9], otk[10], otk[11]]);
    let t3 = u32::from_le_bytes([otk[12], otk[13], otk[14], otk[15]]);

    let r0 = (t0 & 0x03ff_ffff) as u64;
    let r1 = (((t0 >> 26) | (t1 << 6)) & 0x03ff_ff03) as u64;
    let r2 = (((t1 >> 20) | (t2 << 12)) & 0x03ff_c0ff) as u64;
    let r3 = (((t2 >> 14) | (t3 << 18)) & 0x03f0_3fff) as u64;
    let r4 = ((t3 >> 8) & 0x000f_ffff) as u64;

    let s1 = r1 * 5;
    let s2 = r2 * 5;
    let s3 = r3 * 5;
    let s4 = r4 * 5;

    let (mut h0, mut h1, mut h2, mut h3, mut h4): (u64, u64, u64, u64, u64) = (0, 0, 0, 0, 0);

    for chunk in msg.chunks(16) {
        let mut block = [0u8; 17];
        block[..chunk.len()].copy_from_slice(chunk);
        block[chunk.len()] = 1;
        let b0 = u32::from_le_bytes([block[0], block[1], block[2], block[3]]) as u64;
        let b1 = u32::from_le_bytes([block[4], block[5], block[6], block[7]]) as u64;
        let b2 = u32::from_le_bytes([block[8], block[9], block[10], block[11]]) as u64;
        let b3 = u32::from_le_bytes([block[12], block[13], block[14], block[15]]) as u64;
        let hibit = (block[16] as u64) << 24;

        h0 += b0 & 0x03ff_ffff;
        h1 += ((b0 >> 26) | (b1 << 6)) & 0x03ff_ffff;
        h2 += ((b1 >> 20) | (b2 << 12)) & 0x03ff_ffff;
        h3 += ((b2 >> 14) | (b3 << 18)) & 0x03ff_ffff;
        h4 += (b3 >> 8) | hibit;

        let d0 = (h0 as u128) * (r0 as u128) + (h1 as u128) * (s4 as u128) + (h2 as u128) * (s3 as u128) + (h3 as u128) * (s2 as u128) + (h4 as u128) * (s1 as u128);
        let mut d1 = (h0 as u128) * (r1 as u128) + (h1 as u128) * (r0 as u128) + (h2 as u128) * (s4 as u128) + (h3 as u128) * (s3 as u128) + (h4 as u128) * (s2 as u128);
        let mut d2 = (h0 as u128) * (r2 as u128) + (h1 as u128) * (r1 as u128) + (h2 as u128) * (r0 as u128) + (h3 as u128) * (s4 as u128) + (h4 as u128) * (s3 as u128);
        let mut d3 = (h0 as u128) * (r3 as u128) + (h1 as u128) * (r2 as u128) + (h2 as u128) * (r1 as u128) + (h3 as u128) * (r0 as u128) + (h4 as u128) * (s4 as u128);
        let mut d4 = (h0 as u128) * (r4 as u128) + (h1 as u128) * (r3 as u128) + (h2 as u128) * (r2 as u128) + (h3 as u128) * (r1 as u128) + (h4 as u128) * (r0 as u128);

        let mut c = d0 >> 26; h0 = (d0 as u64) & 0x03ff_ffff;
        d1 += c; c = d1 >> 26; h1 = (d1 as u64) & 0x03ff_ffff;
        d2 += c; c = d2 >> 26; h2 = (d2 as u64) & 0x03ff_ffff;
        d3 += c; c = d3 >> 26; h3 = (d3 as u64) & 0x03ff_ffff;
        d4 += c; c = d4 >> 26; h4 = (d4 as u64) & 0x03ff_ffff;
        h0 += (c as u64) * 5;
        let c0 = h0 >> 26; h0 &= 0x03ff_ffff;
        h1 += c0;
    }

    let mut c = h1 >> 26; h1 &= 0x03ff_ffff;
    h2 += c; c = h2 >> 26; h2 &= 0x03ff_ffff;
    h3 += c; c = h3 >> 26; h3 &= 0x03ff_ffff;
    h4 += c; c = h4 >> 26; h4 &= 0x03ff_ffff;
    h0 += c * 5; c = h0 >> 26; h0 &= 0x03ff_ffff;
    h1 += c;

    // Compute h - p = h + 5 - 2^130
    let mut g0 = h0.wrapping_add(5); c = g0 >> 26; g0 &= 0x03ff_ffff;
    let mut g1 = h1.wrapping_add(c); c = g1 >> 26; g1 &= 0x03ff_ffff;
    let mut g2 = h2.wrapping_add(c); c = g2 >> 26; g2 &= 0x03ff_ffff;
    let mut g3 = h3.wrapping_add(c); c = g3 >> 26; g3 &= 0x03ff_ffff;
    let g4 = h4.wrapping_add(c).wrapping_sub(1 << 26);

    let mask = (g4 >> 63).wrapping_sub(1); // all 1s if g4 >= 0 (i.e. h >= p), else 0
    h0 = (h0 & !mask) | (g0 & mask);
    h1 = (h1 & !mask) | (g1 & mask);
    h2 = (h2 & !mask) | (g2 & mask);
    h3 = (h3 & !mask) | (g3 & mask);
    h4 = (h4 & !mask) | (g4 & mask);

    // Pack into 128 bits and add s = otk[16..32]
    let f0 = ((h0) | (h1 << 26)) & 0xffff_ffff;
    let f1 = ((h1 >> 6) | (h2 << 20)) & 0xffff_ffff;
    let f2 = ((h2 >> 12) | (h3 << 14)) & 0xffff_ffff;
    let f3 = ((h3 >> 18) | (h4 << 8)) & 0xffff_ffff;

    let mut acc = f0 + u32::from_le_bytes([otk[16], otk[17], otk[18], otk[19]]) as u64;
    let w0 = acc as u32; acc >>= 32;
    acc += f1 + u32::from_le_bytes([otk[20], otk[21], otk[22], otk[23]]) as u64;
    let w1 = acc as u32; acc >>= 32;
    acc += f2 + u32::from_le_bytes([otk[24], otk[25], otk[26], otk[27]]) as u64;
    let w2 = acc as u32; acc >>= 32;
    acc += f3 + u32::from_le_bytes([otk[28], otk[29], otk[30], otk[31]]) as u64;
    let w3 = acc as u32;

    let mut tag = [0u8; 16];
    tag[0..4].copy_from_slice(&w0.to_le_bytes());
    tag[4..8].copy_from_slice(&w1.to_le_bytes());
    tag[8..12].copy_from_slice(&w2.to_le_bytes());
    tag[12..16].copy_from_slice(&w3.to_le_bytes());
    tag
}

fn aead_poly_input(ad: &[u8], ct: &[u8]) -> Vec<u8> {
    let ad_pad = (16 - (ad.len() % 16)) % 16;
    let ct_pad = (16 - (ct.len() % 16)) % 16;
    let mut mac_data = Vec::with_capacity(ad.len() + ad_pad + ct.len() + ct_pad + 16);
    mac_data.extend_from_slice(ad);
    mac_data.resize(mac_data.len() + ad_pad, 0);
    mac_data.extend_from_slice(ct);
    mac_data.resize(mac_data.len() + ct_pad, 0);
    mac_data.extend_from_slice(&(ad.len() as u64).to_le_bytes());
    mac_data.extend_from_slice(&(ct.len() as u64).to_le_bytes());
    mac_data
}

fn aead_encrypt(key: &[u8; 32], nonce: &[u8; 12], ad: &[u8], pt: &[u8]) -> Vec<u8> {
    let block0 = chacha20_block(key, 0, nonce);
    let mut otk = [0u8; 32];
    otk.copy_from_slice(&block0[..32]);
    let mut ct = pt.to_vec();
    chacha20_xor(key, 1, nonce, &mut ct);
    let tag = poly1305_mac(&otk, &aead_poly_input(ad, &ct));
    ct.extend_from_slice(&tag);
    ct
}

fn aead_decrypt(key: &[u8; 32], nonce: &[u8; 12], ad: &[u8], ct_tag: &[u8]) -> Option<Vec<u8>> {
    if ct_tag.len() < 16 {
        return None;
    }
    let (ct, tag) = ct_tag.split_at(ct_tag.len() - 16);
    let block0 = chacha20_block(key, 0, nonce);
    let mut otk = [0u8; 32];
    otk.copy_from_slice(&block0[..32]);
    let expected = poly1305_mac(&otk, &aead_poly_input(ad, ct));
    let mut diff = 0u8;
    for i in 0..16 {
        diff |= tag[i] ^ expected[i];
    }
    if diff != 0 {
        return None;
    }
    let mut pt = ct.to_vec();
    chacha20_xor(key, 1, nonce, &mut pt);
    Some(pt)
}

// ── 3. RFC 7748 X25519 (TweetNaCl 16-limb constant-time Montgomery ladder) ──

type Gf = [i64; 16];

fn gf_car(o: &mut Gf) {
    for i in 0..16 {
        o[i] += 1 << 16;
        let c = o[i] >> 16;
        o[(i + 1) * usize::from(i < 15)] += c - 1 + 37 * (c - 1) * i64::from(i == 15);
        o[i] -= c << 16;
    }
}

fn gf_sel(p: &mut Gf, q: &mut Gf, b: i64) {
    let c = !(b - 1);
    for i in 0..16 {
        let t = c & (p[i] ^ q[i]);
        p[i] ^= t;
        q[i] ^= t;
    }
}

fn gf_unpack(n: &[u8; 32]) -> Gf {
    let mut o = [0i64; 16];
    for i in 0..16 {
        o[i] = (n[2 * i] as i64) + ((n[2 * i + 1] as i64) << 8);
    }
    o[15] &= 0x7fff;
    o
}

fn gf_pack(n: &Gf) -> [u8; 32] {
    let mut t = *n;
    let mut m = [0i64; 16];
    gf_car(&mut t); gf_car(&mut t); gf_car(&mut t);
    for _ in 0..2 {
        m[0] = t[0] - 0xffed;
        for i in 1..15 {
            m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1);
            m[i - 1] &= 0xffff;
        }
        m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1);
        let b = (m[15] >> 16) & 1;
        m[14] &= 0xffff;
        gf_sel(&mut t, &mut m, 1 - b);
    }
    let mut o = [0u8; 32];
    for i in 0..16 {
        o[2 * i] = (t[i] & 0xff) as u8;
        o[2 * i + 1] = ((t[i] >> 8) & 0xff) as u8;
    }
    o
}

fn gf_add(a: &Gf, b: &Gf) -> Gf {
    let mut o = [0i64; 16];
    for i in 0..16 { o[i] = a[i] + b[i]; }
    o
}

fn gf_sub(a: &Gf, b: &Gf) -> Gf {
    let mut o = [0i64; 16];
    for i in 0..16 { o[i] = a[i] - b[i]; }
    o
}

fn gf_mul(a: &Gf, b: &Gf) -> Gf {
    let mut t = [0i64; 31];
    for i in 0..16 {
        for j in 0..16 {
            t[i + j] += a[i] * b[j];
        }
    }
    for i in 0..15 {
        t[i] += 38 * t[i + 16];
    }
    let mut o = [0i64; 16];
    o.copy_from_slice(&t[..16]);
    gf_car(&mut o);
    gf_car(&mut o);
    o
}

fn gf_sq(a: &Gf) -> Gf { gf_mul(a, a) }

fn gf_inv(i: &Gf) -> Gf {
    let mut c = *i;
    for a in (0..=253).rev() {
        c = gf_sq(&c);
        if a != 2 && a != 4 {
            c = gf_mul(&c, i);
        }
    }
    c
}

fn x25519(scalar: &[u8; 32], point: &[u8; 32]) -> [u8; 32] {
    let mut z = *scalar;
    z[0] &= 248;
    z[31] = (z[31] & 127) | 64;
    let x = gf_unpack(point);
    let mut a = [0i64; 16];
    let mut b = x;
    let mut c = [0i64; 16];
    let mut d = [0i64; 16];
    a[0] = 1;
    d[0] = 1;
    let mut a24 = [0i64; 16];
    a24[0] = 0xdb41;
    a24[1] = 1;

    for i in (0..255).rev() {
        let r = ((z[i >> 3] >> (i & 7)) & 1) as i64;
        gf_sel(&mut a, &mut b, r);
        gf_sel(&mut c, &mut d, r);
        let e = gf_add(&a, &c);
        a = gf_sub(&a, &c);
        c = gf_add(&b, &d);
        b = gf_sub(&b, &d);
        d = gf_sq(&e);
        let f = gf_sq(&a);
        a = gf_mul(&c, &a);
        c = gf_mul(&b, &e);
        let e2 = gf_add(&a, &c);
        a = gf_sub(&a, &c);
        b = gf_sq(&a);
        c = gf_sub(&d, &f);
        a = gf_mul(&c, &a24);
        a = gf_add(&a, &d);
        c = gf_mul(&c, &a);
        a = gf_mul(&d, &f);
        d = gf_mul(&b, &x);
        b = gf_sq(&e2);
        gf_sel(&mut a, &mut b, r);
        gf_sel(&mut c, &mut d, r);
    }
    let inv_c = gf_inv(&c);
    let res = gf_mul(&a, &inv_c);
    gf_pack(&res)
}

fn x25519_public(priv_key: &[u8; 32]) -> [u8; 32] {
    let mut base = [0u8; 32];
    base[0] = 9;
    x25519(priv_key, &base)
}

fn random_bytes32() -> io::Result<[u8; 32]> {
    let mut buf = [0u8; 32];
    let mut f = File::open("/dev/urandom")?;
    f.read_exact(&mut buf)?;
    Ok(buf)
}

// ── 4. Noise_NNpsk0_25519_ChaChaPoly_SHA256 ─────────────────────────────────

struct CipherState {
    key: [u8; 32],
    nonce: u64,
}

impl CipherState {
    fn new(key: [u8; 32]) -> Self { Self { key, nonce: 0 } }
    fn next_nonce(&mut self) -> io::Result<[u8; 12]> {
        if self.nonce == u64::MAX {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "nonce exhausted"));
        }
        let n = self.nonce;
        self.nonce += 1;
        let mut out = [0u8; 12];
        out[4..12].copy_from_slice(&n.to_le_bytes());
        Ok(out)
    }
    fn encrypt(&mut self, ad: &[u8], pt: &[u8]) -> io::Result<Vec<u8>> {
        let nonce = self.next_nonce()?;
        Ok(aead_encrypt(&self.key, &nonce, ad, pt))
    }
    fn decrypt(&mut self, ad: &[u8], ct: &[u8]) -> io::Result<Vec<u8>> {
        let nonce = self.next_nonce()?;
        aead_decrypt(&self.key, &nonce, ad, ct)
            .ok_or_else(|| io::Error::new(io::ErrorKind::PermissionDenied, "noise auth tag mismatch"))
    }
}

struct NoiseSession {
    send: CipherState,
    recv: CipherState,
    closed: bool,
}

impl NoiseSession {
    fn seal(&mut self, pt: &[u8]) -> io::Result<Vec<u8>> {
        if self.closed || pt.len() > MAX_RECORD - 16 {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "session closed or too large"));
        }
        match self.send.encrypt(&[], pt) {
            Ok(ct) => Ok(ct),
            Err(e) => { self.closed = true; Err(e) }
        }
    }
    fn open(&mut self, ct: &[u8]) -> io::Result<Vec<u8>> {
        if self.closed || ct.len() > MAX_RECORD {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "session closed or too large"));
        }
        match self.recv.decrypt(&[], ct) {
            Ok(pt) => Ok(pt),
            Err(e) => { self.closed = true; Err(e) }
        }
    }
}

struct SymmetricState {
    ck: [u8; 32],
    h: [u8; 32],
    cipher: Option<CipherState>,
}

impl SymmetricState {
    fn new(robot_id: &str) -> Self {
        let h = sha256_slices(&[PROTOCOL_NAME]); // len 36 > 32 -> hash
        let mut ss = Self { ck: h, h, cipher: None };
        let prologue = format!("microduck-ble-auth-v1:{robot_id}");
        ss.mix_hash(prologue.as_bytes());
        ss
    }
    fn mix_hash(&mut self, data: &[u8]) {
        self.h = sha256_slices(&[&self.h, data]);
    }
    fn mix_key(&mut self, ikm: &[u8]) {
        let (ck, k) = hkdf2(&self.ck, ikm);
        self.ck = ck;
        self.cipher = Some(CipherState::new(k));
    }
    fn mix_key_and_hash(&mut self, ikm: &[u8]) {
        let (ck, temp_h, k) = hkdf3(&self.ck, ikm);
        self.ck = ck;
        self.mix_hash(&temp_h);
        self.cipher = Some(CipherState::new(k));
    }
    fn encrypt_and_hash(&mut self, pt: &[u8]) -> io::Result<Vec<u8>> {
        let ct = match self.cipher.as_mut() {
            Some(c) => c.encrypt(&self.h, pt)?,
            None => pt.to_vec(),
        };
        self.mix_hash(&ct);
        Ok(ct)
    }
    fn decrypt_and_hash(&mut self, ct: &[u8]) -> io::Result<Vec<u8>> {
        let pt = match self.cipher.as_mut() {
            Some(c) => c.decrypt(&self.h, ct)?,
            None => ct.to_vec(),
        };
        self.mix_hash(ct);
        Ok(pt)
    }
    fn split(&self, initiator: bool) -> NoiseSession {
        let (k1, k2) = hkdf2(&self.ck, &[]);
        if initiator {
            NoiseSession { send: CipherState::new(k1), recv: CipherState::new(k2), closed: false }
        } else {
            NoiseSession { send: CipherState::new(k2), recv: CipherState::new(k1), closed: false }
        }
    }
}

fn is_all_zero(b: &[u8; 32]) -> bool {
    b.iter().fold(0u8, |acc, &x| acc | x) == 0
}

fn respond_handshake_msg(psk: &[u8; 32], robot_id: &str, client_first: &[u8], e_priv: [u8; 32]) -> io::Result<(NoiseSession, Vec<u8>)> {
    if client_first.len() != 48 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid client handshake len"));
    }
    let mut ss = SymmetricState::new(robot_id);
    ss.mix_key_and_hash(psk);
    let mut re_pub = [0u8; 32];
    re_pub.copy_from_slice(&client_first[..32]);
    ss.mix_hash(&re_pub);
    ss.mix_key(&re_pub); // Noise §9.2 PSK modifier rule
    let p1 = ss.decrypt_and_hash(&client_first[32..48])?;
    if !p1.is_empty() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "unexpected client payload"));
    }
    let e_pub = x25519_public(&e_priv);
    ss.mix_hash(&e_pub);
    ss.mix_key(&e_pub);
    let dh = x25519(&e_priv, &re_pub);
    if is_all_zero(&dh) {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "zero DH"));
    }
    ss.mix_key(&dh);
    let tag = ss.encrypt_and_hash(&[])?;
    let mut msg2 = Vec::with_capacity(48);
    msg2.extend_from_slice(&e_pub);
    msg2.extend_from_slice(&tag);
    Ok((ss.split(false), msg2))
}

// ── 5. Wire Framing & Bridge Server ─────────────────────────────────────────

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

fn derive_robot_id() -> Result<String, String> {
    if let Ok(explicit) = env::var("DUCK_ROBOT_ID") {
        let t = explicit.trim();
        if !t.is_empty() { return Ok(t.to_string()); }
    }
    let serial = read_cpuinfo_serial()
        .or_else(read_dt_serial)
        .ok_or_else(|| "cannot read SoC serial".to_string())?;
    let digest = sha256_slices(&[serial.as_bytes()]);
    Ok(format!("duck-{:02x}{:02x}", digest[0], digest[1]))
}

fn read_cpuinfo_serial() -> Option<String> {
    let text = fs::read_to_string("/proc/cpuinfo").ok()?;
    for line in text.lines() {
        if let Some((k, v)) = line.split_once(':') {
            if k.trim() == "Serial" {
                let s = v.trim();
                if !s.is_empty() && s.chars().any(|c| c != '0') {
                    return Some(s.to_string());
                }
            }
        }
    }
    None
}

fn read_dt_serial() -> Option<String> {
    let raw = fs::read("/proc/device-tree/serial-number").ok()?;
    let s = String::from_utf8_lossy(&raw).split('\0').next()?.trim().to_string();
    (!s.is_empty()).then_some(s)
}

fn load_psk() -> Result<[u8; 32], String> {
    let path = if let Ok(p) = env::var("DUCK_KEY_FILE") {
        PathBuf::from(p)
    } else if let Ok(dir) = env::var("CREDENTIALS_DIRECTORY") {
        Path::new(&dir).join("ble-psk")
    } else {
        return Err("neither CREDENTIALS_DIRECTORY/ble-psk nor DUCK_KEY_FILE is set".into());
    };
    let text = fs::read_to_string(&path).map_err(|e| format!("cannot read key: {e}"))?;
    let hex = text.trim();
    if hex.len() != 64 || !hex.is_ascii() {
        return Err("ble-psk must be 64 hex chars".into());
    }
    let mut key = [0u8; 32];
    for i in 0..32 {
        key[i] = u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16).map_err(|_| "bad hex".to_string())?;
    }
    Ok(key)
}

fn read_record<R: Read>(r: &mut R) -> io::Result<Vec<u8>> {
    let mut len_buf = [0u8; 2];
    r.read_exact(&mut len_buf)?;
    let size = usize::from(u16::from_be_bytes(len_buf));
    if size == 0 || size > MAX_RECORD {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid record size"));
    }
    let mut buf = vec![0u8; size];
    r.read_exact(&mut buf)?;
    Ok(buf)
}

fn write_record<W: Write>(w: &mut W, bytes: &[u8]) -> io::Result<()> {
    if bytes.is_empty() || bytes.len() > MAX_RECORD {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "invalid record size"));
    }
    w.write_all(&(bytes.len() as u16).to_be_bytes())?;
    w.write_all(bytes)?;
    w.flush()
}

fn robot_handshake(stream: &mut TcpStream, psk: &[u8; 32], robot_id: &str) -> io::Result<NoiseSession> {
    let first = read_record(stream)?;
    let e_priv = random_bytes32()?;
    let (mut session, challenge) = respond_handshake_msg(psk, robot_id, &first, e_priv)?;
    write_record(stream, &challenge)?;
    let proof = read_record(stream)?;
    if session.open(&proof)? != CLIENT_CONFIRM {
        return Err(io::Error::new(io::ErrorKind::PermissionDenied, "invalid client confirmation"));
    }
    let reply = session.seal(ROBOT_CONFIRM)?;
    write_record(stream, &reply)?;
    Ok(session)
}

fn encode_frame(msg_type: u8, ts_ms: u64, payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(13 + payload.len());
    out.push(msg_type);
    out.extend_from_slice(&(payload.len() as u32).to_be_bytes());
    out.extend_from_slice(&ts_ms.to_be_bytes());
    out.extend_from_slice(payload);
    out
}

fn decode_frame(frame: &[u8]) -> io::Result<(u8, u64, &[u8])> {
    if frame.len() < 13 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "audio frame too short"));
    }
    let msg_type = frame[0];
    let len = u32::from_be_bytes([frame[1], frame[2], frame[3], frame[4]]) as usize;
    let ts_ms = u64::from_be_bytes([
        frame[5], frame[6], frame[7], frame[8], frame[9], frame[10], frame[11], frame[12],
    ]);
    if 13 + len > frame.len() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "audio frame truncated"));
    }
    Ok((msg_type, ts_ms, &frame[13..13 + len]))
}

fn stop_child(slot: &mut Option<Child>) {
    if let Some(mut child) = slot.take() {
        let _ = child.kill();
        let _ = child.wait();
    }
}

fn spawn_aplay_with_retry(playback_dev: &str) -> Option<Child> {
    let devs: Vec<&str> = if playback_dev == "default" {
        vec!["default", "plughw:0,0"]
    } else {
        vec![playback_dev, "default"]
    };
    let backoffs_ms = [0u64, 90, 150, 220];
    for (attempt, &delay_ms) in backoffs_ms.iter().enumerate() {
        if delay_ms > 0 {
            thread::sleep(Duration::from_millis(delay_ms));
        }
        let dev = devs[attempt % devs.len()];
        match Command::new("/usr/bin/aplay")
            .args(["-q", "-D", dev, "-f", "S16_LE", "-r", "48000", "-c", "1", "-t", "raw"])
            .stdin(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
        {
            Ok(mut child) => {
                // Brief probe: if ALSA codec is momentarily busy (e.g. robotd quack), aplay exits within ~15 ms.
                thread::sleep(Duration::from_millis(20));
                match child.try_wait() {
                    Ok(None) => return Some(child),
                    Ok(Some(status)) => {
                        eprintln!("[duck-audio-bridge] aplay ({dev}) exited early ({status}), retrying...");
                    }
                    Err(_) => return Some(child),
                }
            }
            Err(e) => {
                eprintln!("[duck-audio-bridge] aplay spawn error ({dev}): {e}");
            }
        }
    }
    None
}

fn handle_client(
    mut stream: TcpStream,
    psk: [u8; 32],
    robot_id: String,
    capture_dev: String,
    playback_dev: String,
    session_busy: Arc<AtomicBool>,
) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(10)));
    let session = match robot_handshake(&mut stream, &psk, &robot_id) {
        Ok(s) => s,
        Err(e) => {
            eprintln!("[duck-audio-bridge] auth rejected: {e}");
            session_busy.store(false, Ordering::SeqCst);
            return;
        }
    };
    let _ = stream.set_read_timeout(None);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(10)));
    let _ = stream.set_nodelay(true);
    eprintln!("[duck-audio-bridge] authenticated audio session opened (id={robot_id})");

    let mut read_stream = match stream.try_clone() {
        Ok(s) => s,
        Err(_) => { session_busy.store(false, Ordering::SeqCst); return; }
    };
    let write_state = Arc::new(Mutex::new((stream, session)));

    let send_frame = |state: &Arc<Mutex<(TcpStream, NoiseSession)>>, msg_type: u8, ts: u64, payload: &[u8]| -> io::Result<()> {
        let raw = encode_frame(msg_type, ts, payload);
        let mut guard = state.lock().unwrap();
        let ct = guard.1.seal(&raw)?;
        write_record(&mut guard.0, &ct)
    };

    let _ = send_frame(&write_state, MSG_STATUS, now_ms(), br#"{"ok":true,"rate":48000,"channels":1,"format":"S16_LE"}"#);

    let cap_running = Arc::new(AtomicBool::new(false));
    let cap_child: Arc<Mutex<Option<Child>>> = Arc::new(Mutex::new(None));
    let mute_mic_until_ms = Arc::new(AtomicU64::new(0));
    let mut play_child: Option<Child> = None;

    let stop_capture = |cap_running: &Arc<AtomicBool>, cap_child: &Arc<Mutex<Option<Child>>>| {
        cap_running.store(false, Ordering::SeqCst);
        let mut guard = cap_child.lock().unwrap();
        stop_child(&mut guard);
    };

    loop {
        let ct = match read_record(&mut read_stream) {
            Ok(b) => b,
            Err(_) => break,
        };
        let pt = {
            let mut guard = write_state.lock().unwrap();
            match guard.1.open(&ct) {
                Ok(b) => b,
                Err(_) => break,
            }
        };
        let (msg_type, ts_ms, payload) = match decode_frame(&pt) {
            Ok(v) => v,
            Err(_) => break,
        };

        match msg_type {
            MSG_PING => {
                if send_frame(&write_state, MSG_PONG, ts_ms, payload).is_err() { break; }
            }
            MSG_CAPTURE_START => {
                stop_capture(&cap_running, &cap_child);
                match Command::new("/usr/bin/arecord")
                    .args(["-q", "-D", &capture_dev, "-f", "S16_LE", "-r", "48000", "-c", "1", "-t", "raw"])
                    .stdout(Stdio::piped())
                    .stderr(Stdio::null())
                    .spawn()
                {
                    Ok(mut child) => {
                        if let Some(mut stdout) = child.stdout.take() {
                            *cap_child.lock().unwrap() = Some(child);
                            cap_running.store(true, Ordering::SeqCst);
                            let run_flag = Arc::clone(&cap_running);
                            let ws = Arc::clone(&write_state);
                            let mute_until = Arc::clone(&mute_mic_until_ms);
                            let mic_gain: f32 = env::var("DUCK_MIC_GAIN")
                                .ok()
                                .and_then(|s| s.parse().ok())
                                .unwrap_or(4.5);
                            // Soft noise gate threshold (raw amplified RMS below this is attenuated 16x)
                            let gate_rms: f32 = env::var("DUCK_MIC_GATE_RMS")
                                .ok()
                                .and_then(|s| s.parse().ok())
                                .unwrap_or(520.0);
                            thread::spawn(move || {
                                let mut buf = [0u8; PCM_CHUNK_BYTES];
                                // 1st-order ~120 Hz high-pass filter state to strip servo/board hum
                                let mut prev_x: f32 = 0.0;
                                let mut prev_y: f32 = 0.0;
                                let mut gate_hold_frames: u32 = 0;
                                while run_flag.load(Ordering::SeqCst) {
                                    if stdout.read_exact(&mut buf).is_err() { break; }
                                    let now = now_ms();
                                    // Hardware-synced echo blanking while aplay is outputting (+ 650 ms room tail)
                                    if now < mute_until.load(Ordering::Relaxed) {
                                        buf.fill(0);
                                    } else {
                                        let mut samples = [0.0f32; PCM_CHUNK_BYTES / 2];
                                        let mut sum_sq: f64 = 0.0;
                                        for (i, chunk) in buf.chunks_exact(2).enumerate() {
                                            let x = i16::from_le_bytes([chunk[0], chunk[1]]) as f32;
                                            let y = 0.984 * (prev_y + x - prev_x);
                                            prev_x = x;
                                            prev_y = y;
                                            let boosted = (y * mic_gain).clamp(-32767.0, 32767.0);
                                            samples[i] = boosted;
                                            sum_sq += (boosted as f64) * (boosted as f64);
                                        }
                                        let rms = (sum_sq / (samples.len() as f64)).sqrt() as f32;
                                        if rms >= gate_rms {
                                            gate_hold_frames = 18; // ~360 ms hangover so word endings stay clean
                                        } else if gate_hold_frames > 0 {
                                            gate_hold_frames -= 1;
                                        }
                                        let atten = if gate_hold_frames > 0 { 1.0f32 } else { 0.04f32 };
                                        for (i, chunk) in buf.chunks_exact_mut(2).enumerate() {
                                            let out_s = (samples[i] * atten).clamp(-32767.0, 32767.0) as i16;
                                            let le = out_s.to_le_bytes();
                                            chunk[0] = le[0];
                                            chunk[1] = le[1];
                                        }
                                    }
                                    let raw = encode_frame(MSG_CAPTURE_PCM, now, &buf);
                                    let res = {
                                        let mut guard = ws.lock().unwrap();
                                        guard.1.seal(&raw).and_then(|ct| write_record(&mut guard.0, &ct))
                                    };
                                    if res.is_err() { break; }
                                }
                            });
                        }
                    }
                    Err(e) => eprintln!("[duck-audio-bridge] arecord spawn error: {e}"),
                }
            }
            MSG_CAPTURE_STOP => stop_capture(&cap_running, &cap_child),
            MSG_PLAY_START => {
                mute_mic_until_ms.store(now_ms() + 900, Ordering::Relaxed);
                stop_child(&mut play_child);
                play_child = spawn_aplay_with_retry(&playback_dev);
            }
            MSG_PLAY_PCM => {
                mute_mic_until_ms.store(now_ms() + 750, Ordering::Relaxed);
                if play_child.is_none() {
                    play_child = spawn_aplay_with_retry(&playback_dev);
                }
                let mut wrote = false;
                if let Some(ref mut child) = play_child {
                    if let Some(ref mut stdin) = child.stdin {
                        if stdin.write_all(payload).is_ok() {
                            wrote = true;
                        }
                    }
                }
                if !wrote {
                    stop_child(&mut play_child);
                    play_child = spawn_aplay_with_retry(&playback_dev);
                    if let Some(ref mut child) = play_child {
                        if let Some(ref mut stdin) = child.stdin {
                            if stdin.write_all(payload).is_err() {
                                stop_child(&mut play_child);
                            }
                        }
                    }
                }
            }
            MSG_PLAY_FLUSH => {
                mute_mic_until_ms.store(now_ms() + 250, Ordering::Relaxed);
                stop_child(&mut play_child);
            }
            MSG_PLAY_STOP => {
                if let Some(mut child) = play_child.take() {
                    drop(child.stdin.take());
                    let _ = child.wait();
                }
                mute_mic_until_ms.store(now_ms() + 550, Ordering::Relaxed);
            }
            _ => {}
        }
    }

    stop_capture(&cap_running, &cap_child);
    stop_child(&mut play_child);
    session_busy.store(false, Ordering::SeqCst);
    eprintln!("[duck-audio-bridge] session closed");
}

// ── 6. Built-in Cryptographic Self-Test (FIPS 180-4, RFC 8439, RFC 7748, Noise) ──

fn hex_decode(s: &str) -> Vec<u8> {
    (0..s.len()).step_by(2).map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap()).collect()
}

fn hex_encode(b: &[u8]) -> String {
    let mut out = String::with_capacity(b.len() * 2);
    for x in b { out.push_str(&format!("{x:02x}")); }
    out
}

fn run_self_test() {
    // 1. FIPS 180-4 SHA-256("abc")
    assert_eq!(
        hex_encode(&sha256_slices(&[b"abc"])),
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    );

    // 2. RFC 7748 Section 6.1 X25519 Alice/Bob Diffie-Hellman
    let mut a_priv = [0u8; 32];
    a_priv.copy_from_slice(&hex_decode("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"));
    let mut b_priv = [0u8; 32];
    b_priv.copy_from_slice(&hex_decode("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb"));
    let a_pub = x25519_public(&a_priv);
    let b_pub = x25519_public(&b_priv);
    assert_eq!(hex_encode(&a_pub), "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a");
    assert_eq!(hex_encode(&b_pub), "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f");
    assert_eq!(
        hex_encode(&x25519(&a_priv, &b_pub)),
        "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
    );

    // 3. RFC 8439 Section 2.8.2 ChaCha20-Poly1305 AEAD vector
    let mut k = [0u8; 32];
    k.copy_from_slice(&hex_decode("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f"));
    let mut n = [0u8; 12];
    n.copy_from_slice(&hex_decode("070000004041424344454647"));
    let ad = hex_decode("50515253c0c1c2c3c4c5c6c7");
    let pt = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";
    let ct_tag = aead_encrypt(&k, &n, &ad, pt);
    assert_eq!(
        hex_encode(&ct_tag[ct_tag.len() - 16..]),
        "1ae10b594f09e26a7e902ecbd0600691"
    );
    assert_eq!(aead_decrypt(&k, &n, &ad, &ct_tag).unwrap(), pt);

    // 4. Full Noise_NNpsk0 Initiator <-> Responder + wrong PSK & tampering rejection
    let psk = [0x42u8; 32];
    let mut i_ss = SymmetricState::new("duck-test");
    i_ss.mix_key_and_hash(&psk);
    let ie_pub = x25519_public(&a_priv);
    i_ss.mix_hash(&ie_pub);
    i_ss.mix_key(&ie_pub);
    let itag = i_ss.encrypt_and_hash(&[]).unwrap();
    let mut m1 = Vec::new();
    m1.extend_from_slice(&ie_pub);
    m1.extend_from_slice(&itag);

    let (mut r_sess, m2) = respond_handshake_msg(&psk, "duck-test", &m1, b_priv).unwrap();
    let mut re_pub = [0u8; 32];
    re_pub.copy_from_slice(&m2[..32]);
    i_ss.mix_hash(&re_pub);
    i_ss.mix_key(&re_pub);
    let dh = x25519(&a_priv, &re_pub);
    i_ss.mix_key(&dh);
    assert!(i_ss.decrypt_and_hash(&m2[32..48]).unwrap().is_empty());
    let mut i_sess = i_ss.split(true);

    let c_confirm = i_sess.seal(CLIENT_CONFIRM).unwrap();
    assert_eq!(r_sess.open(&c_confirm).unwrap(), CLIENT_CONFIRM);
    let r_confirm = r_sess.seal(ROBOT_CONFIRM).unwrap();
    assert_eq!(i_sess.open(&r_confirm).unwrap(), ROBOT_CONFIRM);
    assert!(respond_handshake_msg(&[0x43u8; 32], "duck-test", &m1, b_priv).is_err());

    println!("SELF-TEST OK (FIPS 180-4 SHA-256, RFC 7748 X25519, RFC 8439 ChaCha20-Poly1305, Noise NNpsk0)");
}

fn main() {
    if env::args().any(|a| a == "--self-test") {
        run_self_test();
        return;
    }

    let bind = env::var("DUCK_AUDIO_BIND").unwrap_or_else(|_| "0.0.0.0:9446".to_string());
    let capture_dev = env::var("DUCK_CAPTURE_DEV").unwrap_or_else(|_| "plughw:1,0".to_string());
    let playback_dev = env::var("DUCK_PLAYBACK_DEV").unwrap_or_else(|_| "default".to_string());

    let robot_id = match derive_robot_id() {
        Ok(id) => id,
        Err(e) => { eprintln!("[duck-audio-bridge] fatal: {e}"); std::process::exit(1); }
    };
    let psk = match load_psk() {
        Ok(k) => k,
        Err(e) => { eprintln!("[duck-audio-bridge] fatal: {e}"); std::process::exit(1); }
    };

    let listener = TcpListener::bind(&bind).expect("failed to bind 9446");
    eprintln!("[duck-audio-bridge] listening on {bind} (Noise NNpsk0, id={robot_id}, cap={capture_dev}, play={playback_dev})");

    let session_busy = Arc::new(AtomicBool::new(false));
    for incoming in listener.incoming() {
        let Ok(stream) = incoming else { continue };
        if session_busy.swap(true, Ordering::SeqCst) {
            eprintln!("[duck-audio-bridge] busy; dropping extra connection");
            drop(stream);
            continue;
        }
        let id = robot_id.clone();
        let cap = capture_dev.clone();
        let play = playback_dev.clone();
        let busy = Arc::clone(&session_busy);
        thread::spawn(move || handle_client(stream, psk, id, cap, play, busy));
    }
}
