// Jalankan: node --test web/siapkan.test.mjs
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { baca, HALAMAN, isi } from "./siapkan.mjs";

const CONTOH = {
  nama_pengelola: "Pengelola <Uji> & Co",
  alamat_pengelola: "Jalan Uji 1",
  email_kontak: "kontak@uji.invalid",
  email_pelindungan_data: "data@uji.invalid",
  tanggal_berlaku: "1 Januari 2030",
};

test("halaman terisi penuh, dan teksnya aman untuk HTML", () => {
  for (const nama of HALAMAN) {
    const html = isi(baca(nama), CONTOH);
    assert.match(html, /Pengelola &lt;Uji&gt; &amp; Co/);
    assert.match(html, /href="mailto:kontak@uji\.invalid"/);
  }
});

test("contoh yang belum diisi ditolak", () => {
  const kosong = JSON.parse(readFileSync(new URL("isian.contoh.json", import.meta.url), "utf8"));
  assert.deepEqual(Object.keys(kosong), Object.keys(CONTOH));
  for (const nama of HALAMAN) assert.throws(() => isi(baca(nama), kosong), /kosong atau salah/);
});

test("satu isian yang kosong atau salah sudah cukup untuk menolak", () => {
  const privasi = baca("kebijakan-privasi.html");
  for (const kunci of Object.keys(CONTOH)) {
    for (const buruk of ["", "  ", "[ISIAN: x]", "TODO", "-", undefined, 1]) {
      assert.throws(() => isi(privasi, { ...CONTOH, [kunci]: buruk }), new RegExp(kunci));
    }
  }
  for (const buruk of ["bukan email", "x@example.com"]) {
    assert.throws(() => isi(privasi, { ...CONTOH, email_kontak: buruk }), /email_kontak/);
  }
  assert.throws(() => isi(privasi, { ...CONTOH, tanggal_berlaku: "nanti" }), /tanggal_berlaku/);
  assert.throws(() => isi('<mark data-isian="Salah Tulis">[ISIAN: x]</mark>', CONTOH), /Masih ada/);
});

test("kedua halaman mandiri dan gayanya sama", () => {
  const gaya = HALAMAN.map((nama) => baca(nama).match(/<style>[^]*<\/style>/)[0]);
  assert.equal(gaya[0], gaya[1]);
  for (const nama of HALAMAN) {
    assert.doesNotMatch(baca(nama), /<script|<iframe|<img|<form|rel="stylesheet"|@import|url\(|\son\w+=/i);
  }
});

test("setiap tautan di dalam dan antar halaman punya tujuan", () => {
  const id = Object.fromEntries(
    HALAMAN.map((nama) => [`/${nama.replace(".html", "")}`, new Set([...baca(nama).matchAll(/\sid="([^"]+)"/g)].map((m) => m[1]))]),
  );
  for (const nama of HALAMAN) {
    for (const [, href] of baca(nama).matchAll(/<a[^>]*\shref="([^"]+)"/g)) {
      if (href.startsWith("https://")) continue;
      const [alamat, jangkar] = href.split("#");
      const tujuan = id[alamat || `/${nama.replace(".html", "")}`];
      assert.ok(tujuan, href);
      if (jangkar) assert.ok(tujuan.has(jangkar), href);
    }
  }
});
