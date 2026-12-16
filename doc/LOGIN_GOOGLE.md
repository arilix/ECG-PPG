# Menyiapkan Login Google

Aplikasi memakai Credential Manager ("Masuk dengan Google"). Kode sudah siap; OAuth client harus dibuat sekali di akun Google Cloud pemilik proyek.

## Langkah (https://console.cloud.google.com)
1. Buat atau pilih sebuah project.
2. **Google Auth Platform → Branding**: isi nama aplikasi dan email dukungan.
3. **Audience**: pilih **External**, lalu **Publish app** (status *In production*). Selama masih *Testing*, hanya akun yang didaftarkan sebagai *test user* yang dapat masuk.
4. **Clients → Create client**, jenis **Android**:
   - Package name: `com.example.myapplication`
   - SHA-1: sidik jari kunci penanda APK. Lihat dengan `./gradlew signingReport` (tiap komputer/kunci rilis punya SHA-1 sendiri; daftarkan semuanya).
5. **Create client** lagi, jenis **Web application** (tanpa URL). Salin *Client ID*-nya.
6. Tambahkan ke `local.properties` (tidak ikut git):
   ```
   GOOGLE_WEB_CLIENT_ID=xxxxxxxx.apps.googleusercontent.com
   ```
7. Build ulang, buka Pengaturan → **Masuk**.

## Catatan
- Ponsel/emulator harus punya Google Play services dan minimal satu akun Google.
- Aplikasi hanya meminta nama dan email. Bila kelak menambah akses Drive, scope dan syarat verifikasinya perlu ditinjau lagi.
- ID token tidak diverifikasi di server (aplikasi tidak punya server); login dipakai untuk identitas tampilan saja.
