# Halaman legal nearyou.id

Dua halaman statis berbahasa Indonesia:

| Alamat | Berkas |
| --- | --- |
| `https://nearyou.id/kebijakan-privasi` | [`halaman/kebijakan-privasi.html`](halaman/kebijakan-privasi.html) |
| `https://nearyou.id/ketentuan-layanan` | [`halaman/ketentuan-layanan.html`](halaman/ketentuan-layanan.html) |

Keduanya HTML mandiri: tanpa skrip, cookie, font luar, atau pelacak. Blok `<style>` di kedua berkas harus sama, dan tes memeriksanya.

## Cara kerjanya

Halaman dipasang sebagai *static assets* Cloudflare Workers, tanpa kode Worker, hanya untuk dua alamat di atas dan alamat yang berawalan sama ([`wrangler.jsonc`](wrangler.jsonc)). DNS tidak berubah. Alamat lain di `nearyou.id` tetap menampilkan halaman yang sekarang, dan `api-staging`, `img`, serta subdomain lain tidak tersentuh.

Nama pengelola, alamat, email, dan tanggal berlaku **tidak ada di repo**, karena repo ini publik. Di berkas sumber, tempatnya ditandai `[ISIAN: …]`. Nilainya ditulis di `isian.json`, yang diabaikan git. Wrangler menjalankan [`siapkan.mjs`](siapkan.mjs) sebelum setiap pemasangan. Kalau ada isian yang kosong atau jelas salah, pemasangan berhenti. Skrip ini tidak tahu apakah nama atau alamatnya benar, jadi baca hasilnya di `dist/` sebelum memasang.

## Yang diperlukan

- Node 22.19 ke atas atau 24. Wrangler 4 tidak jalan di Node 23.7. Perintah di bawah membawa Node 24 sendiri lewat `npx`, jadi Node di Mac tidak perlu diganti.
- Untuk memasang: akun Cloudflare yang memegang zona `nearyou.id`.

Semua perintah dijalankan dari folder `web/`.

## Coba di Mac

1. Salin contohnya, lalu isi kelima nilainya. Tanggal ditulis seperti `1 Januari 2027`:

   ```bash
   cp isian.contoh.json isian.json
   ```

2. Jalankan tes:

   ```bash
   node --test siapkan.test.mjs
   ```

3. Buka halamannya di `http://127.0.0.1:8799/kebijakan-privasi`:

   ```bash
   npx -p node@24 -p wrangler@4.177.0 wrangler dev --port 8799
   ```

4. Coba pemasangan tanpa mengirim apa pun:

   ```bash
   npx -p node@24 -p wrangler@4.177.0 wrangler deploy --dry-run
   ```

## Pasang ke nearyou.id

Lakukan hanya setelah isi halaman disetujui dan syarat di bagian berikutnya terpenuhi.

1. Masuk ke Cloudflare. Browser akan terbuka:

   ```bash
   npx -p node@24 -p wrangler@4.177.0 wrangler login
   ```

2. Pasang:

   ```bash
   npx -p node@24 -p wrangler@4.177.0 wrangler deploy
   ```

3. Periksa hasilnya. Kedua alamat harus menjawab `200` tanpa `set-cookie`:

   ```bash
   curl -sI https://nearyou.id/kebijakan-privasi
   ```

   ```bash
   curl -sI https://nearyou.id/ketentuan-layanan
   ```

4. Pastikan API staging masih menjawab seperti sebelumnya:

   ```bash
   curl -sI https://api-staging.nearyou.id/health/live
   ```

5. Buka Pengaturan di aplikasi, lalu buka Kebijakan Privasi dari sana. Dari halaman itu, buka juga Ketentuan Layanan.

6. Catat versi yang tayang, supaya bisa dilacak versi mana yang disetujui pengguna. Beri tag git beranotasi `halaman-<YYYY-MM-DD>` pada commit yang dipasang, lalu simpan salinan folder `dist/` di luar repo. Isi `dist/` memuat alamat pengelola, jadi jangan di-commit.

Untuk kembali ke versi sebelumnya:

```bash
npx -p node@24 -p wrangler@4.177.0 wrangler rollback
```

Untuk mencabut kedua halaman, sehingga alamatnya kembali menampilkan halaman lama:

```bash
npx -p node@24 -p wrangler@4.177.0 wrangler delete
```

## Sebelum rilis

- Pernyataan "posisi saat membuka Sekitar tidak kami simpan" baru benar kalau langkah log di [`docs/07-Operations.md`](../docs/07-Operations.md) ("Log settings for the Nearby request position") sudah dijalankan di production.
- Halaman ditulis untuk rilis Android. Tambahkan Masuk dengan Apple, App Store, dan APNs sebelum rilis iPhone.
- Perbarui halaman dan tanggal berlakunya setiap kali data yang dikumpulkan, layanan pihak ketiga, atau masa simpan berubah. Contohnya saat iklan atau unggah gambar dinyalakan.
