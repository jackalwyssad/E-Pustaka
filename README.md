# E-Pustaka

Aplikasi perpustakaan digital berbasis Android (Kotlin) yang menggunakan **Firebase Authentication** dan **Cloud Firestore** untuk penyimpanan data real-time. Proyek ini juga dilengkapi backend lokal/cloud berbasis **Node.js** untuk mendukung layanan langganan **E-Pustaka Plus** (pembayaran QRIS), laporan admin dengan ekspor Excel, serta pembaca buku privat.

---

## Fitur Utama

### Pengguna (Member)
- **Autentikasi Akun**: Daftar akun baru dengan verifikasi email, login, reset kata sandi melalui email (dengan validasi apakah email sudah terdaftar), serta **Mode Tamu** untuk menjelajahi katalog dan membaca cuplikan buku tanpa masuk.
- **Katalog & Pencarian**: Halaman beranda dengan sapaan pengguna, *reading streak* harian, daftar buku terpopuler, filter kategori, pencarian real-time berdasarkan judul atau penulis, serta daftar buku favorit.
- **Peminjaman, Sesi Kilat & Antrean**:
  - **Pinjaman Reguler (7 hari)**: Maksimal 3 buku aktif per pengguna dengan pencatatan jatuh tempo dan halaman terakhir yang dibaca.
  - **Sesi Baca Kilat (2 jam)**: Akses baca langsung berdurasi 2 jam lengkap dengan hitung mundur dan pengembalian otomatis saat waktu berakhir.
  - **Sistem Antrean**: Jika stok buku habis (baik reguler maupun Sesi Kilat), pengguna dapat masuk ke antrean. Saat buku dikembalikan, server otomatis meminjamkannya kepada pengantre pertama yang memenuhi syarat. Jika admin menambah stok, pengantre mendapat notifikasi untuk mengambil gilirannya.
  - **Sinkronisasi Buku Dihapus**: Jika admin menghapus buku yang sedang dipinjam atau dibaca, pinjaman aktif otomatis dihentikan dan layar pembaca menutup dengan pemberitahuan.
- **Pembaca Buku**: Cuplikan gratis 20% untuk pengunjung/non-peminjam, akses baca penuh untuk peminjam aktif atau anggota Plus, mode baca gelap (*dark reader*), penyimpanan progres halaman otomatis, dan pembaca privat berbasis halaman aman (`SecureReaderActivity`).
- **Ulasan & Profil**: Hanya pengguna yang sedang atau pernah meminjam buku yang dapat menulis rating dan ulasan. Foto profil dipilih langsung dari galeri perangkat, dan perubahan nama maupun foto profil ikut diperbarui pada ulasan yang sudah ditulis.
- **E-Pustaka Plus**: Paket langganan 30 hari untuk membaca koleksi digital tanpa antre stok, dibayar lewat kode QRIS dengan verifikasi otomatis dan konfirmasi pembayaran.

### Admin
- **Dashboard & Manajemen Data**: Ringkasan jumlah buku, kategori, pengguna, dan daftar pinjaman aktif.
- **Kelola Buku**: Tambah, ubah, dan hapus buku, unggah sampul serta file PDF langsung dari penyimpanan perangkat, serta deteksi jumlah halaman PDF secara otomatis.
- **Kelola Kategori & Pengguna**: Manajemen kategori buku dan pemantauan akun terdaftar.
- **Laporan & Ekspor Excel**: Tampilan laporan tab **Perpustakaan** dan **Langganan & Bayar**, dilengkapi fitur ekspor file `.xlsx` berdasarkan rentang bulan dan tahun.
- **Pengaturan Admin**: Pengaturan harga dasar langganan E-Pustaka Plus dan fitur ganti kata sandi admin.

---

## Teknologi yang Digunakan

| Bagian | Teknologi |
|---|---|
| **Aplikasi Android** | Kotlin (JVM 17), Android SDK `minSdk 24` / `targetSdk 36`, Material 3, XML Layout, ViewBinding |
| **Asinkron & Latar Belakang** | Kotlin Coroutines, WorkManager, Foreground Service (`LibrarySyncService`) |
| **Media & Pembaca** | Coil 2.7 (memuat & cache gambar), Android `PdfRenderer` |
| **Database & Auth** | Firebase Authentication, Cloud Firestore, Firebase Storage (opsional) |
| **Backend (`functions/`)** | Node.js 22, Express 5, Firebase Admin SDK, Firebase Functions, Python + `pymupdf` (render halaman PDF privat) |
| **Pembayaran** | Integrasi QRIS melalui APIQris (mendukung mode *sandbox* maupun *live*) atau Midtrans Sandbox |

---

## Struktur Proyek

```text
perpustakaan2/
├── app/
│   ├── build.gradle.kts
│   ├── google-services.json.example      # Contoh struktur konfigurasi Firebase
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/com/example/perpustakaan2/
│       │   │   ├── adapter/              # Adapter RecyclerView (buku, pinjaman, antrean, ulasan, admin)
│       │   │   ├── data/
│       │   │   │   ├── model/            # Model data (Book, Category, Loan, QueueEntry, Review, User)
│       │   │   │   └── repository/       # Repository Firestore, Auth, Laporan lokal, & EpustakaApi
│       │   │   ├── ui/                   # Activity, Fragment, dialog, pembaca PDF/privat, ekspor Excel
│       │   │   └── util/                 # Constants, CloudUploader, PdfRendererHelper, Notifikasi & Sync
│       │   └── res/                      # Layout XML, drawable, warna, dan tema Material 3
│       └── test/                         # Unit test Android (PaymentQrTest, ReportWorkbookTest)
├── functions/                            # Backend Node.js (API QRIS, laporan, pembaca & upload PDF privat)
│   ├── Dockerfile                        # Image Node 22 + Python PyMuPDF siap deploy ke Render.com
│   ├── local-server.js                   # Server HTTP (mendukung PC lokal & Render.com + Backblaze B2)
│   ├── index.js                          # Entry point Firebase Cloud Functions
│   ├── http-api.js, apiqris.js, payments.js, library.js, reader.js, reports.js, publish.js, media.js, firebase-env.js
│   ├── scripts/                          # Skrip bantu admin (grant-admin, publish-book, sync-local-to-s3, render-book.py)
│   └── test/                             # Unit & integration test backend
├── render.yaml                           # Blueprint deploy gratis ke Render.com
├── firebase.json                         # Konfigurasi proyek & emulator Firebase
├── firestore.rules                       # Aturan keamanan Cloud Firestore
├── firestore.indexes.json                # Indeks query Cloud Firestore
└── storage.rules                         # Aturan keamanan Firebase Storage
```

---

## Prasyarat

Sebelum menjalankan proyek, pastikan perangkat sudah memiliki:
1. **Android Studio** (disarankan versi terbaru dengan JDK 17 bawaan).
2. **Perangkat Android fisik** (USB Debugging aktif) atau **Android Emulator** dengan Android 7.0 (API 24) ke atas.
3. File konfigurasi **`app/google-services.json`** dari proyek Firebase.
4. *(Opsional — hanya diperlukan jika ingin menjalankan backend lokal)* **Node.js 22+** dan **Python 3** dengan pustaka `pymupdf` (`pip install pymupdf`).

---

## Cara Menjalankan Proyek

Proyek ini bisa dijalankan dalam **dua mode**, tergantung kebutuhan pengujian:
- **Mode Standar (Android + Firebase saja)**: Cara tercepat untuk langsung membuka dan mencoba aplikasi di Android Studio (katalog, peminjaman 7 hari, Sesi Kilat 2 jam, antrean, favorit, ulasan, panel admin, dan laporan perpustakaan).
- **Mode Lengkap (Android + Backend Lokal Node.js)**: Diperlukan untuk mencoba fitur **E-Pustaka Plus (pembayaran QRIS)**, **Pembaca Privat**, **Laporan Langganan & Bayar**, dan **Upload PDF langsung dari Admin ke server lokal** (tetap bisa berjalan di paket gratis Firebase Spark tanpa perlu Blaze).

### Opsi 1: Menjalankan Aplikasi Android (Mode Standar)

1. **Clone repositori ini**:
   ```bash
   git clone https://github.com/jackalwyssad/E-Pustaka.git
   cd E-Pustaka
   ```

2. **Pasang file `app/google-services.json`**:
   File ini tidak disertakan di GitHub demi keamanan. Pilih salah satu cara:
   - **Menggunakan database yang sudah ada**: Minta file `google-services.json` dari pemilik proyek, lalu letakkan di `app/google-services.json`.
   - **Membuat proyek Firebase sendiri**:
     1. Buka [Firebase Console](https://console.firebase.google.com/) dan buat proyek baru.
     2. Tambahkan aplikasi Android dengan Package Name: `com.example.perpustakaan2`.
     3. Unduh `google-services.json` dan simpan di `app/google-services.json` (contoh format tersedia di `app/google-services.json.example`).
     4. Aktifkan **Authentication** → *Sign-in method* → **Email/Password**.
     5. Buat database **Cloud Firestore** (untuk demo standar tanpa backend, atur rules sementara agar pengguna yang login dapat membaca/menulis data; untuk keamanan penuh gunakan `firestore.rules` di repositori ini bersama Mode Lengkap).

3. **Buka di Android Studio dan Jalankan**:
   - Buka folder proyek melalui **File → Open** di Android Studio.
   - Tunggu proses **Gradle Sync** hingga selesai.
   - Pilih Emulator atau HP Android yang terhubung, lalu klik tombol **Run (▶)**.
   - Atau jalankan lewat terminal Windows PowerShell:
     ```powershell
     .\gradlew.bat installDebug
     ```

---

### Opsi 2: Menjalankan Mode Lengkap (dengan Backend Lokal Node.js)

Mode ini menjalankan server backend di PC lokal lalu menghubungkannya ke aplikasi Android melalui HTTPS Quick Tunnel.

1. **Siapkan kredensial Service Account Firebase**:
   - Di Firebase Console, buka **Project Settings → Service accounts → Generate new private key**.
   - Simpan file `.json` tersebut **di luar folder repositori** (jangan pernah di-commit ke Git).
   - Setel environment variable di PowerShell:
     ```powershell
     $env:GOOGLE_APPLICATION_CREDENTIALS = 'C:\lokasi\firebase-service-account.json'
     ```
   - Deploy aturan dan indeks Firestore dari root proyek:
     ```powershell
     npx.cmd firebase-tools deploy --only "firestore:rules,firestore:indexes" --project ID_PROYEK_FIREBASE
     ```

2. **Atur konfigurasi backend lokal**:
   - Salin `functions/.env.local.example` menjadi `functions/.env.local`.
   - Isi nilai yang diperlukan:
     - `FIREBASE_PROJECT_ID`: ID proyek Firebase Anda.
     - `EPUSTAKA_PORT`: `8787` (bawaan).
     - `APIQRIS_MODE`: `sandbox` (untuk pengujian) atau `live`.
     - `ENABLE_APIQRIS_CHECKOUT`: `true`.
     - `APIQRIS_API_KEY` dan `APIQRIS_WEBHOOK_SECRET`: kunci dari dashboard APIQris (kosongkan jika hanya ingin menguji pembaca privat/laporan tanpa checkout QRIS).
   - Pasang dependensi dan jalankan server lokal (Terminal 1):
     ```powershell
     cd functions
     npm ci
     npm run start:local
     ```
   - Pastikan server merespons dengan mengecek `http://127.0.0.1:8787/health` (harus mengembalikan `{"ok":true}`).

3. **Aktifkan HTTPS Tunnel agar bisa diakses dari HP Android** (Terminal 2):
   ```powershell
   npx.cmd wrangler tunnel quick-start http://127.0.0.1:8787
   ```
   Salin URL HTTPS yang muncul (format `https://xxxx.trycloudflare.com`), lalu biarkan kedua terminal tetap terbuka selama pengujian.

4. **Hubungkan aplikasi Android ke URL Backend**:
   - Buka file `local.properties` di root proyek, lalu tambahkan baris berikut:
     ```properties
     epustakaApiUrl=https://NAMA-TUNNEL-ANDA.trycloudflare.com
     ```
   - *(Jika menguji callback QRIS di APIQris)* Masukkan `https://NAMA-TUNNEL-ANDA.trycloudflare.com/webhook/apiqris` di pengaturan callback toko APIQris.
   - Jalankan ulang (**Run**) aplikasi dari Android Studio, atau build lewat Gradle:
     ```powershell
     .\gradlew.bat installDebug
     ```

5. **Memberi Hak Akses Admin pada Akun Firebase**:
   Buat akun biasa lewat halaman Register di aplikasi, salin **UID**-nya dari menu Authentication di Firebase Console, lalu jalankan:
   ```powershell
   node functions/scripts/configure-access.js ID_PROYEK_FIREBASE grant-admin UID_ADMIN
   ```
   Setelah berhasil, logout lalu login kembali menggunakan akun tersebut di aplikasi agar token admin aktif.

6. **Mengunggah PDF Buku**:
   - Di Mode Lengkap, admin dapat langsung memilih file PDF dari halaman **Tambah/Edit Buku** di aplikasi Android; server lokal akan merender halaman secara otomatis ke penyimpanan privat (`functions/.private-media/`) menggunakan `pymupdf`.
   - Alternatif lewat CLI PC (setelah metadata buku dibuat di panel admin):
     ```powershell
     node --env-file=functions/.env.local functions/scripts/publish-book.js ID_PROYEK_FIREBASE --local ID_BUKU "C:\lokasi\buku.pdf"
     ```

### Opsi 3: Deploy Gratis 24/7 (Render.com + Backblaze B2 10 GB)

Agar server selalu menyala dengan URL HTTPS permanen tanpa kartu kredit dan file PDF tidak hilang saat server restart:

1. **Buat penyimpanan privat 10 GB gratis di Backblaze B2**:
   - Daftar gratis di [Backblaze B2](https://www.backblaze.com/cloud-storage) (tanpa kartu kredit).
   - Buat bucket baru dengan visibilitas **Private** (misal: `epustaka-books`). Catat **Endpoint** bucket (misal `s3.us-west-004.backblazeb2.com`).
   - Buka **Application Keys → Add a New Application Key**, batasi hanya ke bucket tersebut dengan akses **Read and Write**. Simpan nilai `keyID` dan `applicationKey`.

2. **Deploy backend ke Render.com**:
   - Daftar/login di [Render.com](https://render.com/) menggunakan akun GitHub, lalu pilih **New → Blueprint** (memakai `render.yaml`) atau **New → Web Service** (pilih repo ini, **Root Directory**: `functions`, **Runtime**: `Docker`, **Plan**: `Free`).
   - Isi **Environment Variables** di dashboard Render:
     - `FIREBASE_PROJECT_ID` dan `FIREBASE_SERVICE_ACCOUNT_JSON` (isi teks JSON service account Firebase atau versi Base64-nya).
     - `APIQRIS_MODE` (`live` atau `sandbox`), `ENABLE_APIQRIS_CHECKOUT` (`true`), `APIQRIS_API_KEY`, `APIQRIS_WEBHOOK_SECRET`, serta `APIQRIS_PLUS_PRICE` / `APIQRIS_MAX_PRICE_DIFFERENCE` / `APIQRIS_UNIQUE_MODE` sesuai pengaturan toko.
     - `S3_ENDPOINT` (`https://s3.<region>.backblazeb2.com`), `S3_BUCKET` (nama bucket), `S3_ACCESS_KEY_ID` (`keyID`), `S3_SECRET_ACCESS_KEY` (`applicationKey`). `S3_REGION` opsional (otomatis terdeteksi dari endpoint Backblaze B2).
   - Setelah deploy selesai, uji `https://<nama-service>.onrender.com/health` — pastikan menghasilkan `{"ok":true}`.

3. **Jaga server tetap aktif 24/7**:
   - Buat akun gratis di [cron-job.org](https://cron-job.org/), tambahkan jadwal setiap **10 menit** untuk mengakses `https://<nama-service>.onrender.com/health`.

4. **Hubungkan APK Android & APIQris**:
   - Isi `epustakaApiUrl=https://<nama-service>.onrender.com` pada `local.properties`, lalu build ulang APK (`.\gradlew.bat installDebug`).
   - Perbarui URL callback APIQris menjadi `https://<nama-service>.onrender.com/webhook/apiqris`.
   - *(Opsional — migrasi buku lokal)* Jika sebelumnya sudah ada buku di `functions/.private-media/`, masukkan variabel `S3_*` ke `functions/.env.local` lalu jalankan:
     ```powershell
     npm --prefix functions run sync:s3
     ```

> **Catatan Deploy Cloud (Firebase Blaze)**: Jika ingin menjalankan backend sepenuhnya di Firebase Cloud Functions, salin `functions/.env.example` ke `functions/.env`, simpan secret dengan `firebase functions:secrets:set`, lalu deploy dengan `firebase deploy --only functions:epustakaApiQris,functions:reconcileApiQris,functions:sendLibraryAlert,firestore,storage --project ID_PROYEK_FIREBASE`.

---

## Menjalankan Unit Test

Proyek ini menyediakan unit test untuk bagian Android maupun backend:

- **Unit Test Android** (di root proyek):
  ```powershell
  .\gradlew.bat testDebugUnitTest
  ```
- **Unit Test Backend** (di dalam folder `functions/`):
  ```powershell
  cd functions
  npm test
  ```

---

## Struktur Koleksi Cloud Firestore

| Koleksi | Fungsi |
|---|---|
| `users` | Profil pengguna, peran (`member`/`admin`), foto profil, dan statistik baca |
| `books` | Katalog buku, stok reguler, stok Sesi Kilat, sampul, dan rating rata-rata |
| `categories` | Daftar kategori buku |
| `loans` | Catatan peminjaman aktif dan riwayat (`pinjam` 7 hari / `kilat` 2 jam) |
| `queue` | Antrean peminjaman saat stok buku habis |
| `libraryDevices`, `libraryAlerts` | Perangkat FCM dan antrean pesan privat yang dikelola server |
| `favorites` | Daftar buku favorit masing-masing pengguna |
| `reviews` | Ulasan dan rating buku dari peminjam |
| `bookMedia`, `paymentOrders`, `paymentSettings`, `plusPromos` | Metadata halaman buku privat, transaksi QRIS, pengaturan harga, dan status promo E-Pustaka Plus (dikelola backend) |

---

## Keamanan & File yang Dikecualikan dari Repositori

Demi keamanan kredensial, file berikut sengaja diabaikan melalui `.gitignore` dan **tidak diunggah ke GitHub**:
- `app/google-services.json` — konfigurasi proyek Firebase.
- `local.properties` — path SDK lokal dan URL backend `epustakaApiUrl`.
- `functions/.env.local` & `functions/.secret.local` — API key dan webhook secret pembayaran.
- `*service-account*.json`, `*firebase-adminsdk*.json`, `*.pem`, `*.key` — kunci privat layanan.
- `functions/.private-media/` — berkas PDF dan halaman gambar privat milik buku.

---

## Pengembalian otomatis dan notifikasi

Pada build dengan `epustakaApiUrl`, server Express di Railway menetapkan durasi reguler 7 hari dan sesi kilat 2 jam di `functions/library.js`. Jalankan server terus-menerus agar timer tetap aktif. Saat proses dimulai, `library-scheduler.js` memuat pinjaman aktif dan pesan tertunda dari Firestore. Perpanjangan mengganti timer lama. Pemeriksaan 5 menit tetap berjalan sebagai cadangan.

1. Gunakan proyek Firebase yang sama untuk `google-services.json` dan akun layanan backend. Aktifkan Firebase Cloud Messaging API (v1) dan pastikan akun layanan dapat mengirim pesan. Pertahankan akses koleksi perangkat dan pesan hanya untuk backend.
2. Setelah deploy, periksa `GET /health`. Header `X-Library-Scheduler` bernilai `ready` setelah kedua listener menerima snapshot awal. Status ini tidak menguji penerimaan di HP.
3. Instal APK baru, masuk sebagai anggota dan izinkan notifikasi. Aplikasi mendaftarkan token lewat `POST /library/device`. Pengingat reguler dikirim 24 jam sebelum jatuh tempo dan pengingat kilat 15 menit sebelumnya. Untuk durasi singkat, pengingat paling awal muncul di pertengahan masa pinjam.
4. Untuk uji tanpa mengganggu koleksi asli, gunakan proyek pengujian dan buku dengan satu slot. Aktifkan Mode Demo Peminjaman untuk akun A. Pinjam sebagai A dan antre sebagai B. Tutup aplikasi seperti biasa dan kunci HP. Periksa pengingat, pengembalian otomatis, serta buku yang masuk ke rak B. Ulangi tanpa antrean untuk memastikan stok kembali. Hindari Paksa Berhenti.
5. Jika menggunakan opsi Cloud Functions, sertakan `functions:sendLibraryAlert` dan fungsi rekonsiliasi saat deploy. Jalur ini menggunakan jadwal rekonsiliasi 5 menit untuk tenggat. Timer per pinjaman tersedia di server Express.

Build debug tanpa URL backend tetap mengikuti `Constants.kt` dan `LoanRepository.kt`. Mode tersebut tidak mendaftarkan perangkat ke FCM E-Pustaka.

## Stok dan antrean pada aplikasi yang terhubung ke server

Saat membuat buku, **Stok Awal** menentukan kapasitas pinjaman reguler yang langsung aktif. **Stok Maksimal** membatasi penambahan kapasitas. Angka stok di katalog menunjukkan slot bebas dibandingkan dengan kapasitas aktif. Contohnya, `0/2` bisa berarti satu buku sedang dipinjam dan satu slot sudah dicadangkan untuk pengantre.

- Jika stok awal dan maksimal sama-sama 1, naikkan maksimal menjadi 2 untuk langsung menambah satu slot. Jika batas sudah 2 dan baru satu slot aktif, naikkan stok awal menjadi 2. Perubahan lama tidak diterapkan ulang saat menyimpan judul.
- Jika kedua kolom berubah bersamaan, server menghitung tambahan berdasarkan perubahan stok awal dan membatasinya dengan stok maksimal baru. Jika hanya batas yang naik, server mengaktifkan selisihnya.
- Server mencadangkan slot tambahan sesuai urutan antrean. Pengantre dapat menekan **Pinjam Sekarang** di detail buku atau di **Rak Saya > Antrian Saya**. Sisa slot tersedia untuk peminjaman langsung. Antrean kilat dan reguler terpisah.
- Tanpa perubahan dari admin, pengembalian buku tetap bisa langsung memberi pinjaman kepada satu pengantre. Untuk stok awal 1, antrean reguler sepanjang 5 orang memicu penambahan otomatis satu slot jika batas mengizinkan. Antrean yang menyusut tidak mengurangi kapasitas secara otomatis.

## Mode Demo Peminjaman

Masuk sebagai admin pada APK yang terhubung ke backend, lalu buka **Laporan & Pengaturan > Mode Demo Peminjaman**. Aktifkan sakelar, pilih satu akun, masukkan durasi reguler dan sesi kilat dalam detik, lalu pilih **Simpan**. Durasi awalnya 60 dan 30 detik. Rentang masing-masing 10 sampai 3.600 detik.

Halaman detail buku yang sedang terbuka memperbarui durasi otomatis setelah pengaturan disimpan. Saat akun demo diganti, akun lama dan akun baru menerima sinyal perubahan melalui profil masing-masing di Firestore. Server menerapkan pengaturan ketika membuat pinjaman, termasuk klaim dan peminjaman otomatis dari antrean. Perpanjangan reguler demo menambah satu kali durasi awal pinjaman tersebut. Stok dan riwayat tetap tercatat seperti biasa.

Setelah demo, matikan sakelar dan pilih **Simpan**. Pinjaman baru kembali ke 7 hari dan sesi kilat ke 2 jam. Mengubah pengaturan tidak menggeser jatuh tempo pinjaman yang sudah berjalan.

## Streak membaca

Satu halaman yang tampil dan berhasil disimpan dari pinjaman reguler, sesi kilat, atau Plus menghitung satu hari membaca. Cuplikan dan pramuat tidak dihitung. Server menghitung sekali per tanggal WIB pada saat menerima progres. Riwayat lama memakai angka dan waktu baca terakhir yang sudah tersimpan.

Beranda dan profil memantau profil Firestore. Api merah berarti sudah membaca hari ini. Saat berganti hari, api kembali abu-abu dan jumlah hari kemarin masih bisa dilanjutkan. Jika satu hari penuh terlewat, tampilan menjadi nol. Progres berikutnya memulai streak satu hari. Ketuk indikator beranda untuk melihat status hari ini.
