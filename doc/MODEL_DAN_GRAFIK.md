# Alasan memilih Random Forest dan cara membaca grafik

Perangkat ini alat belajar, bukan alat medis. Model hanya membaca bentuk detak ECG dan denyut PPG pada rekaman yang tersimpan.

## Kenapa Random Forest

1. **Datanya kecil dan berbentuk tabel.** Tiap detak diubah menjadi 54 angka (bentuk gelombang, selang RR, rasio). Untuk data seperti ini, pohon keputusan biasanya cukup, dan jaringan saraf dalam butuh data jauh lebih banyak.
2. **Bisa dijalankan di Android tanpa pustaka ML.** Model diekspor ke JSON (sekitar 1,1 MB per model) lalu dihitung dengan kode Kotlin biasa. Tidak ada TensorFlow atau ONNX, jadi APK tetap kecil dan hasilnya bisa dicocokkan persis dengan Python (9 uji paritas).
3. **Ringan.** Menganalisis rekaman 10 menit cukup beberapa detik di ponsel, tanpa GPU.
4. **Tidak sensitif terhadap skala dan nilai ekstrem**, dan hampir tanpa penyetelan. Cocok untuk proyek kecil dengan sinyal yang tidak sebersih data klinis.
5. **Mudah dijelaskan.** Model berupa kumpulan 60 pohon "jika-maka", bisa diperiksa, dan bobot kelas bisa diatur untuk kelas yang jarang (S, F).
6. **Tidak butuh banyak penyetelan** sehingga hasil di Python dan di aplikasi mudah direproduksi.

Batasannya: Random Forest tidak membaca sinyal mentah panjang seperti jaringan konvolusi, jadi bentuk detak harus dipotong dan diberi fitur lebih dulu. Dokumen ini tidak membandingkannya dengan model lain (CNN, SVM, dan sebagainya); alasan di atas adalah alasan pemilihan, bukan hasil perbandingan.

## Cara membaca grafik

### Matriks kebingungan (`confusion.png`)

![confusion](gambar/confusion.png)

- **Baris** adalah kelas sebenarnya (label MIT-BIH), **kolom** adalah tebakan model. Kelasnya N (normal), S (supraventrikular), V (ventrikular), F (fusi).
- Tiap baris dinormalisasi, jadi angkanya adalah proporsi dari kelas itu. **Diagonal** (kiri atas ke kanan bawah) adalah tebakan benar; makin gelap dan makin dekat 1, makin baik.
- Angka di luar diagonal menunjukkan salah tebak. Misalnya baris S yang banyak jatuh ke kolom N berarti detak S dikira normal.
- Hasil: N dan V dikenali baik (recall 0,96), S (0,08) dan F (0,00) lemah karena jumlahnya sedikit dan mirip N pada satu sadapan. Akurasi 92,4% didominasi kelas N, jadi lihat juga recall per kelas dan F1 makro (0,48).
- Uji dilakukan pada rekaman pasien yang tidak dipakai melatih.

### Perbandingan bentuk sinyal (`bandingan_sinyal.png`)

![bandingan](gambar/bandingan_sinyal.png)

- Atas: ECG MIT-BIH, 6 detik. Bawah: ECG dari alat pada sumbu waktu yang sama.
- Pada ECG yang valid, terlihat lonjakan tajam berulang (gelombang R) dengan jarak kira-kira sama, dan garis dasar yang relatif datar di antaranya.
- Sinyal alat berbentuk gigi gergaji rapat sekitar 5 kali per detik tanpa kompleks QRS. Itu tanda keluaran AD8232 berosilasi (sekitar 120 Hz, teralias), bukan detak jantung.

### Cuplikan rekaman 2 jam (`rekaman_2jam_cuplikan.png`)

![cuplikan](gambar/rekaman_2jam_cuplikan.png)

- Tiga panel 6 detik diambil di menit 5, 45, dan 105. Jika ketiganya sama-sama gigi gergaji, masalahnya tetap sepanjang rekaman dan bukan gangguan sesaat.
- Sumbu y adalah nilai ADC 12 bit (0–4095). Banyak titik menempel di 0 berarti sinyal jatuh ke batas bawah.

### PPG 10 menit (`ppg_10menit.png`)

![ppg](gambar/ppg_10menit.png)

- **Panel atas:** cuplikan denyut. Setiap puncak (atau lembah, karena polaritas IR terbalik dibanding BIDMC) adalah satu denyut nadi.
- **Panel tengah:** BPM per jendela. Garis yang stabil di sekitar 99 dengan naik turun kecil adalah hasil yang wajar; lonjakan tajam biasanya gerakan jari.
- **Panel bawah:** histogram selang antar-denyut. Puncak yang sempit berarti denyut teratur; ekor panjang berarti ada denyut terlewat atau artefak.

### Hasil analisis di aplikasi

- **Jendela valid** adalah potongan 10 detik yang lolos pemeriksaan kualitas. Jika 0, aplikasi tidak membaca bentuk detak (kasus ECG alat saat ini).
- **Kemiripan bentuk (r)** adalah korelasi templat rata-rata sesi dengan templat acuan (MIT-BIH atau BIDMC). Mendekati 1 berarti mirip; ini bukan bukti kemampuan diagnosis.
- Grafik templat menampilkan bentuk rata-rata satu detak/denyut: garis acuan dan garis sesi sebaiknya hampir berimpit.
