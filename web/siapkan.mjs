// Mengisi tanda isian di halaman/ dengan nilai dari isian.json, lalu menulis hasilnya ke dist/.
// Wrangler menjalankan berkas ini sebelum setiap pemasangan (build.command di wrangler.jsonc).
// Kalau ada isian yang kosong atau salah, berkas ini gagal dan pemasangan berhenti.
import { mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { pathToFileURL } from "node:url";

export const HALAMAN = ["kebijakan-privasi.html", "ketentuan-layanan.html"];
const TANDA = /<mark data-isian="([a-z_]+)">[^<]*<\/mark>/g;

const aman = (teks) =>
  teks.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);

export function isi(html, nilai) {
  const salah = new Set();
  const hasil = html.replace(TANDA, (tanda, kunci) => {
    const teks = typeof nilai[kunci] === "string" ? nilai[kunci].trim() : "";
    const email = kunci.startsWith("email_");
    const sah = email
      ? /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(teks) && !/@example\./i.test(teks)
      : kunci !== "tanggal_berlaku" || /^\d{1,2} [A-Z][a-z]+ \d{4}$/.test(teks); // contoh: 1 Januari 2027
    if (teks.length < 3 || /[[\]]|isian|todo|\btbd\b/i.test(teks) || !sah) {
      salah.add(kunci);
      return tanda;
    }
    return email ? `<a href="mailto:${aman(teks)}">${aman(teks)}</a>` : aman(teks);
  });
  if (salah.size) throw new Error(`Isian kosong atau salah: ${[...salah].join(", ")}`);
  // Jaring terakhir: tanda yang salah tulis tidak cocok dengan TANDA, tetapi tetap tertangkap di sini.
  if (/<mark|data-isian|\[ISIAN/i.test(hasil)) throw new Error("Masih ada tanda isian di halaman.");
  return hasil;
}

export const baca = (nama) => readFileSync(new URL(`halaman/${nama}`, import.meta.url), "utf8");

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const dist = new URL("dist/", import.meta.url);
  rmSync(dist, { recursive: true, force: true }); // hasil lama tidak boleh ikut terpasang
  try {
    let nilai;
    try {
      nilai = JSON.parse(readFileSync(new URL("isian.json", import.meta.url), "utf8"));
    } catch (e) {
      throw new Error(`isian.json belum ada atau tidak terbaca (salin dari isian.contoh.json): ${e.message}`);
    }
    const jadi = HALAMAN.map((nama) => [nama, isi(baca(nama), nilai)]);
    mkdirSync(dist);
    for (const [nama, html] of jadi) writeFileSync(new URL(nama, dist), html);
    writeFileSync(new URL("_headers", dist), readFileSync(new URL("halaman/_headers", import.meta.url)));
    console.log("Kedua halaman siap di dist/.");
  } catch (e) {
    console.error(`DITOLAK. ${e.message}`);
    process.exit(1);
  }
}
