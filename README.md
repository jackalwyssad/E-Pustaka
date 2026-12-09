# E-Pustaka

Aplikasi Perpustakaan Digital berbasis Android (Kotlin) dengan arsitektur berbasis Repository, **Firebase Authentication**, **Cloud Firestore** (real-time), pembaca PDF bawaan (`PdfRenderer`), serta unggah media lintas perangkat tanpa memerlukan paket berbayar Firebase Blaze.

---

## Fitur Utama

### 1. Autentikasi & Manajemen Akun
- **Login & Registrasi**: Pendaftaran akun member menggunakan email dan kata sandi melalui Firebase Authentication.
- **Lupa Kata Sandi**: Mengirim tautan reset kata sandi ke email pengguna (disertai validasi apakah email sudah terdaftar di sistem).
- **Mode Tamu (Guest)**: Pengguna dapat menjelajahi katalog, melihat ulasan, dan membaca cuplikan buku tanpa login.
- **Akun Admin Bawaan**: Tersedia tombol login cepat untuk Admin guna mengelola buku, kategori, dan pengguna.

### 2. Katalog, Pencarian & Favorit
- **Beranda**: Menampilkan sapaan pengguna, *reading streak* harian, filter kategori dinamis, daftar **Buku Terpopuler**, dan **Koleksi Buku**.
- **Pencarian**: Pencarian real-time berdasarkan judul atau penulis serta filter kategori.
- **Buku Favorit**: Simpan buku ke daftar favorit pribadi yang tersinkronisasi per akun.

### 3. Peminjaman Reguler, Sesi Kilat & Antrean
- **Pinjaman Reguler (7 Hari)**: Batas maksimal 3 buku aktif sekaligus per pengguna dengan pelacakan jatuh tempo dan halaman terakhir yang dibaca.
- **Sesi Baca Kilat (2 Jam)**: Akses baca langsung selama 2 jam tanpa menunggu antrean reguler, lengkap dengan *countdown timer* di pembaca PDF dan pengembalian otomatis saat waktu habis.
- **Sistem Antrean (Queue)**: Jika stok reguler habis, pengguna dapat masuk ke antrean peminjaman dan mengklaim buku saat giliran tersedia.
- **Penanganan Buku Dihapus**: Jika Admin menghapus buku yang sedang dipinjam atau sedang dibaca, pinjaman aktif dan antrean otomatis dihentikan, dan layar pembaca PDF/detail buku langsung menutup dengan pemberitahuan.

### 4. Pembaca PDF Terintegrasi (`PdfRendererHelper`)
- **Cuplikan Gratis (20%)**: Pengunjung atau pengguna yang belum meminjam hanya dapat membaca 20% awal isi buku.
- **Akses Penuh**: Peminjam aktif (7 hari maupun Sesi Kilat) dapat membaca seluruh halaman dengan slider navigasi, mode gelap (*dark reader*), dan sinkronisasi progres halaman otomatis ke Firestore.
- **Smart Disk Cache**: Berkas PDF yang telah diunduh otomatis disimpan di cache perangkat sehingga pembacaan berikutnya jauh lebih cepat.

### 5. Ulasan, Rating & Profil
- **Validasi Pemberi Ulasan**: Hanya pengguna yang pernah atau sedang meminjam buku (7 hari atau Sesi Kilat) yang dapat memberikan rating dan menulis ulasan; pengguna lain hanya dapat membaca ulasan.
- **Edit & Hapus Ulasan**: Pemilik ulasan dapat memperbarui atau menghapus ulasannya sendiri, dan rata-rata rating buku dihitung ulang otomatis.
- **Foto & Nama Profil Real-Time**: Foto profil dapat dipilih langsung dari galeri perangkat (dikompresi otomatis lalu diunggah ke Cloud). Perubahan nama maupun foto profil otomatis ikut memperbarui data pada seluruh ulasan milik pengguna tersebut.

### 6. Panel Admin
- **Dashboard Statistik**: Pantau ringkasan jumlah buku, kategori, dan pengguna terdaftar.
- **Kelola Buku (Tambah / Edit / Hapus)**:
  - Pilih sampul dan berkas PDF langsung dari penyimpanan HP (lintas versi Android dengan `OpenDocument`, penanganan rotasi EXIF, dan kompresi gambar sampul otomatis).
  - Dukungan multi-host Cloud gratis (`CloudUploader`) dengan DNS IPv4-first serta konversi otomatis tautan Google Drive / Dropbox menjadi tautan unduhan langsung.
  - Deteksi jumlah halaman PDF secara instan langsung dari berkas lokal.
- **Kelola Kategori & Pengguna**: Tambah/edit/hapus kategori buku serta pantau daftar akun pengguna.

---

## Teknologi & Dependensi

| Komponen | Keterangan |
|---|---|
| **Bahasa** | Kotlin (Java Compatibility 17) |
| **SDK Android** | `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36` |
| **UI & Layout** | Material 3 (`material`), XML Layout, ViewBinding, ConstraintLayout, RecyclerView, SwipeRefreshLayout |
| **Backend & Database** | Firebase Authentication, Cloud Firestore, Firebase Storage (opsional) |
| **Jaringan & Media** | OkHttp (via Firebase/CloudUploader), Coil (image loading & caching), Android `PdfRenderer` |
| **Asynchronous** | Kotlin Coroutines & Flow (`kotlinx-coroutines-android`, `kotlinx-coroutines-play-services`) |

---

## Struktur Proyek

```text
app/src/main/java/com/example/perpustakaan2/
├── adapter/
│   ├── AdminBookAdapter.kt
│   ├── BookAdapter.kt
│   ├── CategoryChipAdapter.kt
│   ├── LoanAdapter.kt
│   ├── ManageCategoryAdapter.kt
│   ├── PopularBookAdapter.kt
│   ├── QueueAdapter.kt
│   ├── ReviewAdapter.kt
│   └── UserAdapter.kt
├── data/
│   ├── model/
│   │   ├── Book.kt
│   │   ├── Category.kt
│   │   ├── Loan.kt
│   │   ├── QueueEntry.kt
│   │   ├── Review.kt
│   │   └── User.kt
│   └── repository/
│       ├── AuthRepository.kt
│       ├── BookRepository.kt
│       ├── CategoryRepository.kt
│       ├── LoanRepository.kt
│       ├── QueueRepository.kt
│       └── UserRepository.kt
├── ui/
│   ├── fragment/
│   │   ├── BookshelfFragment.kt
│   │   ├── HomeFragment.kt
│   │   ├── ProfileFragment.kt
│   │   └── SearchFragment.kt
│   ├── AddEditBookActivity.kt
│   ├── AdminDashboardActivity.kt
│   ├── BookDetailActivity.kt
│   ├── FavoritesActivity.kt
│   ├── LoginActivity.kt
│   ├── MainActivity.kt
│   ├── ManageCategoriesActivity.kt
│   ├── PdfReaderActivity.kt
│   ├── ReadingHistoryActivity.kt
│   ├── RegisterActivity.kt
│   ├── SplashActivity.kt
│   └── UserListActivity.kt
└── util/
    ├── CloudUploader.kt
    ├── Constants.kt
    ├── DummyData.kt
    └── PdfRendererHelper.kt
```

---

## Struktur Koleksi Cloud Firestore

Aplikasi menggunakan 7 koleksi utama pada Cloud Firestore (didefinisikan di `Constants.kt`):
- `users` — Profil pengguna, role (`member` / `admin`), foto profil, dan *reading streak*.
- `books` — Data buku, stok reguler, stok Sesi Kilat, URL sampul, URL PDF, dan rata-rata rating.
- `categories` — Daftar kategori buku.
- `loans` — Catatan peminjaman aktif maupun riwayat (`pinjam` 7 hari / `kilat` 2 jam), progres halaman, dan status (`aktif`, `dikembalikan`, `buku_dihapus`, dll).
- `queue` — Daftar antrean peminjaman saat stok buku habis.
- `favorites` — Daftar buku favorit tiap pengguna.
- `reviews` — Ulasan dan rating buku dari peminjam.

---

## Akun Admin

Masukkan email dan kata sandi akun Firebase di form **Login** yang sama. Akun dengan izin admin membuka Dashboard Admin setelah masuk.

---

## Panduan Setup Database (Firebase)

Bagian ini untuk menjalankan demo lama. Untuk checkout QRIS, laporan langganan, dan pembaca privat, ikuti [setup E-Pustaka Plus](#e-pustaka-plus-dan-laporan-admin) dengan aturan Firestore di repositori.

Demi keamanan, file `google-services.json` **tidak disertakan** di repositori ini (diabaikan melalui `.gitignore`). Gunakan salah satu cara berikut untuk menjalankan project:

### Cara 1: Menggunakan Database yang Sama (Kolaborator)
1. Minta file `google-services.json` dari pemilik repositori.
2. Letakkan file tersebut di dalam folder `app/`:
   ```text
   perpustakaan2/app/google-services.json
   ```
3. Buka project di Android Studio, lakukan **Sync Project with Gradle Files**, lalu jalankan aplikasi.

### Cara 2: Membuat Project Firebase Sendiri
1. Buka [Firebase Console](https://console.firebase.google.com/) dan buat project baru.
2. Tambahkan aplikasi Android dengan **Package Name**: `com.example.perpustakaan2`.
3. Unduh `google-services.json` lalu simpan ke `app/google-services.json` (dapat mengacu pada format di `app/google-services.json.example`).
4. Aktifkan layanan berikut di Firebase Console:
   - **Authentication**: *Sign-in method* $\rightarrow$ Aktifkan provider **Email/Password**.
   - **Cloud Firestore**: Buat database, lalu pada tab **Rules** atur akses:
     ```javascript
     rules_version = '2';
     service cloud.firestore {
       match /databases/{database}/documents {
         match /{document=**} {
           allow read, write: if request.auth != null;
         }
       }
     }
     ```
5. Lakukan **Gradle Sync** di Android Studio dan jalankan aplikasi.

---

## Cara Menjalankan Aplikasi

1. Clone repositori:
   ```bash
   git clone https://github.com/jackalwyssad/E-Pustaka.git
   ```
2. Pasang file `app/google-services.json`.
3. Buka folder project di **Android Studio**.
4. Tunggu proses **Gradle Sync** selesai, lalu klik **Run** pada Emulator atau perangkat Android fisik (Android 7.0 / API 24 ke atas).

### Catatan Pengujian Durasi Pinjam (Untuk Demo / Presentasi)
Jika ingin menguji pengembalian otomatis dalam hitungan menit saat demo, Anda dapat mengubah sementara perhitungan `dueDate` pada `LoanRepository.kt`:
- Pinjaman reguler (baris 59) dan Sesi Kilat (baris 133) menggunakan satuan **milidetik**, misalnya `now + (5 * 60_000L)` untuk durasi 5 menit.

## E-Pustaka Plus dan Laporan Admin

Di **Laporan Admin → Ekspor Excel**, pilih laporan perpustakaan, langganan, atau keduanya. Isi bulan dan tahun awal serta akhir. Kedua bulan batas ikut dihitung dan setiap laporan punya lembar sendiri di file `.xlsx`. Jika laporan melebihi kapasitas data dalam satu permintaan, ekspor per rentang yang lebih pendek.

E-Pustaka Plus memberi akses baca di aplikasi selama 30 hari dengan Rp90.000. Backend mengonfirmasi pembayaran, menghitung masa aktif, dan memasukkan transaksi ke laporan. Panel admin menampilkan dan mengekspor laporan.

### Setup proyek pengujian

1. Gunakan proyek Firebase pengujian dengan Auth, Firestore, dan bucket privat. Build yang memakai aturan di repositori memerlukan aplikasi yang dikonfigurasi dengan endpoint backend. Firebase Functions, Scheduler, dan Storage dapat memerlukan billing yang terpisah dari biaya QRIS.
2. Dari folder `functions`, jalankan `npm ci` dan `npm test` dengan Node 22. Salin `functions/.env.example` ke `functions/.env`, isi `PRIVATE_BOOK_BUCKET`, dan aktifkan `ENABLE_QRIS_SANDBOX=true` untuk simulator. Simpan Server Key **Midtrans Sandbox** dengan `firebase functions:secrets:set MIDTRANS_SANDBOX_SERVER_KEY --project PROJECT_ID`. Kunci disimpan di backend.
3. Deploy aturan dan backend ke proyek pengujian dengan `firebase deploy --only functions:epustaka,functions:reconcileQris,firestore,storage --project PROJECT_ID`. Gunakan URL HTTPS fungsi `epustaka` untuk aplikasi dan tambahkan `/webhook/midtrans` ke URL yang didaftarkan di Midtrans Sandbox. Pastikan akun layanan fungsi dapat membaca bucket privat.
4. Gunakan akun Firebase Authentication yang valid untuk admin. Dengan kredensial admin proyek, jalankan `node functions/scripts/configure-access.js PROJECT_ID grant-admin UID`, lalu masuk kembali untuk memperbarui token. Build dengan `./gradlew.bat assembleDebug -PepustakaApiUrl=URL_HTTPS_FUNGSI`.
5. Jalankan satu pembayaran simulasi, cek statusnya di Profil → E-Pustaka Plus, lalu cek **Dashboard Admin → Laporan → Langganan & Bayar**. Fungsi `epustaka` memakai Midtrans Sandbox.

### Hubungkan APIQris dengan GoPay Merchant

1. Di APIQris, pastikan QRIS toko terhubung dan HP pendamping menerima notifikasi GoPay Merchant. Gunakan kunci uji `AQ_TEST_` untuk simulasi. Jika Firebase CLI belum terpasang, gunakan `npx.cmd firebase-tools login` di Windows. Simpan API Key dan nilai **Private Key** untuk callback di Firebase Secret Manager. Masukkan nilainya saat diminta.

   ```powershell
   npx.cmd firebase-tools functions:secrets:set APIQRIS_API_KEY --project PROJECT_ID
   npx.cmd firebase-tools functions:secrets:set APIQRIS_WEBHOOK_SECRET --project PROJECT_ID
   ```

2. Di `functions/.env`, gunakan `APIQRIS_MODE=sandbox` dan `ENABLE_APIQRIS_CHECKOUT=true` untuk proyek pengujian. Isi `PRIVATE_BOOK_BUCKET` untuk pembaca privat. Jika toko memiliki beberapa QRIS, isi `APIQRIS_QRIS_ACCOUNT_ID` dengan ID akun QRIS dari endpoint `/v1/qris-accounts`.
3. Deploy dengan `npx.cmd firebase-tools deploy --only functions:epustakaApiQris,functions:reconcileApiQris,firestore,storage --project PROJECT_ID`. Ambil URL fungsi HTTPS `epustakaApiQris` dari hasil deploy. Di **Pengaturan toko** APIQris, simpan URL itu dengan akhiran `/webhook/apiqris`, lalu gunakan **Uji callback**.
4. Build Android dengan `./gradlew.bat assembleDebug -PepustakaApiUrl=URL_HTTPS_FUNGSI`. Buat tagihan dari E-Pustaka, simulasikan pembayaran APIQris dalam mode uji, lalu lihat masa Plus dan Laporan Admin. Callback hanya memicu pengecekan. Pemberian akses memakai status resmi tagihan dari APIQris.
5. Untuk pilot uang sungguhan, pakai proyek produksi terpisah, `APIQRIS_MODE=live`, kunci `AQ_LIVE_`, dan kunci callback toko produksi. Checkout bawaan nonaktif sampai `ENABLE_APIQRIS_CHECKOUT=true` ditetapkan. Pastikan biaya GoPay Merchant dan dana masuk melalui uji pilot sebelum membuka checkout. APIQris mendapat status melalui notifikasi HP merchant.

Di dashboard admin, buka **Atur Harga Langganan** untuk menyimpan harga dasar dalam rupiah. Perubahan berlaku langsung untuk tagihan baru dan pop-up pertama akun yang memenuhi syarat. Tagihan yang sudah dibuat memakai nominal yang tercatat saat tagihan dibuat. Harga admin disimpan terpisah untuk mode live dan sandbox. Saat admin belum pernah menyimpan harga, server memakai `APIQRIS_PLUS_PRICE` atau harga bawaan Rp90.000.

Admin bisa mengganti sandi dari **Dashboard Admin → Ganti Kata Sandi** dengan memasukkan sandi sekarang dan sandi baru dua kali.

Android menampilkan **Total bayar** sesuai QRIS. Mode produksi menerima nominal tepat secara bawaan. Jika pemilik menyetujui pemakaian kode unik, atur mode **kurang** di dashboard APIQris dan tentukan toleransi melalui `APIQRIS_MAX_PRICE_DIFFERENCE`, misalnya `99` untuk pengurangan maksimal Rp99. Integrasi produksi menerima penyesuaian ke bawah dalam toleransi itu dan mencatat nominal aslinya serta total aktual. Laporan menampilkan biaya, refund, dan pencairan sebagai **Belum tersedia** jika APIQris belum menyediakan data tersebut. [Dokumentasi APIQris](https://apiqris.com/dokumentasi)

Untuk uji live dengan kode unik tambahan, pilih **Ditambah ke harga** pada QRIS toko, setel `APIQRIS_UNIQUE_MODE=add`, lalu tentukan tambahan maksimum melalui `APIQRIS_MAX_PRICE_DIFFERENCE`. Contohnya `APIQRIS_PLUS_PRICE=1000` dan `APIQRIS_MAX_PRICE_DIFFERENCE=999` membatasi total bayar hingga Rp1.999.

### Demo APIQris di Firebase Spark tanpa Blaze

Jalankan backend di PC dengan Node.js. Firebase Authentication dan Cloud Firestore tetap memakai proyek yang sama dengan konfigurasi APK. APIQris dan Android terhubung ke PC melalui URL HTTPS sementara. URL Quick Tunnel bisa berubah ketika tunnel dinyalakan kembali. [Cloudflare Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/)

1. Dari proyek pengujian Firebase, buka **Project settings → Service accounts → Generate new private key**. Simpan JSON di luar repositori. Di PowerShell, isi variabel `GOOGLE_APPLICATION_CREDENTIALS` dengan lokasi file. Gunakan proyek pengujian yang memiliki katalog contoh dan aturan Firestore di repositori. [Firebase Admin SDK](https://firebase.google.com/docs/admin/setup#initialize_the_sdk_in_non-google_environments)

   ```powershell
   $env:GOOGLE_APPLICATION_CREDENTIALS = 'C:\lokasi\firebase-service-account.json'
   npx.cmd firebase-tools deploy --only 'firestore:rules,firestore:indexes' --project ID_PROYEK_UJI
   ```

2. Salin `functions/.env.local.example` ke `functions/.env.local`. Isi ID proyek, `APIQRIS_API_KEY` dengan kunci uji `AQ_TEST_…`, dan `APIQRIS_WEBHOOK_SECRET` dengan Private Key callback untuk mode uji. Isi `ENABLE_APIQRIS_CHECKOUT=true` dan pertahankan `APIQRIS_MODE=sandbox`. File `.env.local` diabaikan Git.

   ```powershell
   npm.cmd --prefix functions ci
   npm.cmd --prefix functions run start:local
   ```

3. Buka PowerShell kedua. Pastikan `http://127.0.0.1:8787/health` merespons, lalu jalankan Quick Tunnel. Biarkan kedua terminal tetap terbuka.

   ```powershell
   Invoke-RestMethod http://127.0.0.1:8787/health
   npx.cmd wrangler tunnel quick-start http://127.0.0.1:8787
   ```

4. Di **Pengaturan toko** APIQris, isi callback dengan URL HTTPS tunnel yang ditambah `/webhook/apiqris`, lalu tekan **Uji callback**. Untuk tombol **Run** di Android Studio, simpan URL dasar tunnel di `local.properties` sebagai `epustakaApiUrl=https://NAMA-TUNNEL.trycloudflare.com`. Gradle juga menerima nilai pengganti lewat opsi `-PepustakaApiUrl`. Saat URL tunnel berubah, perbarui `local.properties` dan alamat callback APIQris. Uji koneksi ini memeriksa tanda tangan callback dan bisa dilakukan sebelum API key sandbox tersedia. [Pengujian APIQris](https://apiqris.com/dokumentasi) · [Wrangler Quick Tunnel](https://developers.cloudflare.com/workers/wrangler/commands/tunnel/)
5. Untuk mencoba baca penuh tanpa Firebase Storage, terbitkan PDF contoh ke penyimpanan privat PC dengan perintah berikut. Buat metadata buku di katalog uji terlebih dahulu. Aplikasi akan menerima gambar halaman melalui backend lokal.

   ```powershell
   node --env-file=functions/.env.local functions/scripts/publish-book.js ID_PROYEK_UJI --local ID_BUKU 'C:\lokasi\contoh.pdf'
   ```

### Terbitkan PDF privat

Simpan metadata buku di panel admin. Untuk setiap file PDF yang berhak didistribusikan, siapkan Python dengan `pymupdf`, Node 22, dan Application Default Credentials yang berwenang. Jalankan `node functions/scripts/publish-book.js PROJECT_ID BUCKET_PRIVAT ID_BUKU PATH_PDF`. Skrip membuat gambar untuk setiap halaman dan menyimpan file asli di bucket privat. Aplikasi pembaca hanya menerima gambar halaman yang diotorisasi.

Untuk katalog lama, inventarisasi PDF terlebih dahulu dan uji migrasi di proyek pengujian. Skrip membersihkan URL lama dari buku dan pinjaman. Cabut tautan publik pada penyedia penyimpanan lama saat beralih ke versi privat. Tinjau pinjaman aktif lama dan gunakan `node functions/scripts/configure-access.js PROJECT_ID trust-existing-loan LOAN_ID` hanya untuk pinjaman yang sah. Rotasikan kredensial demo sebelum merilis build yang ditautkan ke proyek ini.

Build debug tanpa endpoint mempertahankan alur demo lama dan bisa membaca laporan perpustakaan dari Firestore yang sekarang. Gunakan endpoint pengujian untuk menguji pembayaran, aturan akses, dan pembaca privat. Rincian ada di [rencana](tasks/plan.md) dan [checklist](tasks/todo.md).
