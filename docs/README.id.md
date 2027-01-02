# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · Bahasa Indonesia · [Türkçe](README.tr.md) · [Español](README.es.md)

Galaxy Glass Tools adalah modul Vector/libxposed yang menambahkan efek kaca ke SystemUI, One UI Home, Samsung Capture, dan aplikasi sistem berantarmuka pada perangkat Samsung Galaxy. Anda dapat mengatur Panel Cepat, notifikasi dan layar kunci, panel volume, folder serta dock Beranda, dan kontrol tangkapan layar secara terpisah.

## Kompatibilitas

Berjalan pada perangkat Galaxy `arm64-v8a` dengan Android 15 (API 35) atau lebih baru (`targetSdk 37`). Modul memeriksa kelas, metode, dan bidang tiap aplikasi target secara dinamis saat runtime dan menerapkan efek hanya bila syaratnya terpenuhi.

Mulai **Android 15 (One UI 7, Beta)**, Anda dapat menerapkan efek kaca pada dock, folder, dan berbagai menu One UI Home, termasuk menu yang muncul saat ikon ditekan lama. Efek ini juga tersedia di pengaturan panel Edge, SystemUI, dan Samsung Capture. Anda dapat menambahkan aplikasi sistem lainnya ke cakupan modul sekaligus (dukungan One UI 7 masih dalam tahap Beta).

Dock memverifikasi tanda tangan metodenya sendiri sehingga tetap dapat bekerja meski efek Beranda lain tidak tersedia. Saat animasi membuka, menutup, atau beralih aplikasi, latar kaca dock mengikuti pembesaran dan pergeseran wallpaper dengan mulus.

## Bahasa yang didukung

Antarmuka aplikasi mendukung **10 bahasa**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`), dan Español (`es`).

Secara default aplikasi mengikuti bahasa perangkat. Di Android 13 ke atas, Anda dapat memilih bahasa khusus aplikasi melalui **Setelan → Aplikasi → Galaxy Glass Tools → Bahasa**.

## Pemasangan dan pengaturan

1. Pasang APK rilis bertanda tangan dari [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest). Anda dapat mempratinjau efek kaca di aplikasi sebelum mengaktifkan modul.
2. Jika bermigrasi dari aplikasi lama, perbarui One UI Home Tweaks ke 0.21.52 dan Galaxy Capture Tools ke 0.4.15 atau lebih baru; setelan kaca sebelumnya akan diimpor otomatis sekali.
3. Aktifkan Galaxy Glass Tools di Vector atau manajer libxposed API 102 lain, lalu pilih SystemUI, One UI Home, dan Samsung Capture sesuai kebutuhan.
4. Pilih fitur di tab **Target**. Untuk menyertakan aplikasi sistem lain, ketuk **Tambahkan semua aplikasi sistem ke cakupan** lalu setujui di manajer.
5. Buka ulang aplikasi terdampak atau muat ulang proses SystemUI dan One UI Home untuk menerapkan perubahan.

## Cakupan aplikasi sistem

Efek kaca diterapkan pada toolbar standar, tab, bilah pencarian, navigasi, kartu, dialog, popup, dan bottom sheet. Lembar berbagi, latar belakang dan saran Keyboard Samsung, serta toolbar Chrome bawaan memiliki dukungan perenderan khusus. Bilah judul DeX termasuk dalam cakupan SystemUI.

Pemilihan massal melewati daemon sistem tanpa UI serta beberapa aplikasi Google seperti Google Play Store dan Google Play Services. Jika Anda menambahkannya secara manual di Vector, Galaxy Glass Tools memperingatkan potensi dampaknya terhadap pemeriksaan Play Integrity atau deteksi root/Zygisk.

Pilih **Tetap gunakan efek kaca** untuk mempertahankannya, atau ketuk **Hapus dari cakupan** pada dialog maupun kartu peringatan di tab **Target** untuk menghapus seluruh daftar sekaligus.

Modul secara otomatis melepaskan diri dari proses terisolasi seperti perender Chrome dan subproses latar tanpa UI milik Google Play Services (termasuk `:unstable`). Untuk profil kerja, tambahkan aplikasi sistem profil tersebut ke cakupan Vector secara terpisah. Layar autentikasi, jendela terlindungi, dan keyboard saat mengetik kata sandi tetap menggunakan tampilan bawaan.

## Tab Kelola

- **Muat ulang komponen** — Dengan akses root, Anda dapat memuat ulang One UI Home dan Samsung Capture secara terpisah. Home langsung terbuka kembali; Samsung Capture dimulai saat tangkapan atau rekaman berikutnya (tidak tersedia saat merekam atau berbagi layar).
- **Material You** — Menyesuaikan warna aplikasi dengan wallpaper melalui Material 3 Dynamic Color; jika nonaktif atau tidak didukung, digunakan tema biru standar.
- **Lisensi sumber terbuka** — Cari, baca, dan salin teks lengkap [lisensi aplikasi](../LICENSE) serta [lisensi pustaka pihak ketiga](../THIRD_PARTY_NOTICES.md) dalam satu layar.
- **Atur ulang perlindungan crash** — Menghapus blokir semua aplikasi target secara manual; buka ulang aplikasi atau muat ulang prosesnya setelahnya.

## Perlindungan crash, hemat daya, dan performa

CrashGuard otomatis menjeda hook pada proses yang berulang kali crash tepat setelah diluncurkan (ANR latar belakang tidak dihitung) dan diatur ulang otomatis saat versi modul atau aplikasi target berubah.

Saat layar diam, interval tangkapan latar langsung secara bertahap diturunkan hingga 1 detik untuk menghemat daya.

Modul memanfaatkan DexKit untuk menemukan target hook secara dinamis (seperti QuickTiles) dengan cache di memori dan penyimpanan. Build rilis memakai R8 untuk memperkecil DEX, menghapus sumber daya dan metadata tak terpakai, membatasi bahasa ke 10 lokal melalui `localeFilters`, serta hanya menyertakan pustaka native `arm64-v8a`.

## Pengembangan dan lisensi

Lihat [Panduan pengembang](development.md) untuk detail arsitektur dan build.

Berlisensi [MIT License](../LICENSE). Lihat [pemberitahuan pihak ketiga](../THIRD_PARTY_NOTICES.md) untuk lisensi pustaka dependensi.

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
