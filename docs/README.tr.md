# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · Türkçe · [Español](README.es.md)

Galaxy Glass Tools, Samsung Galaxy cihazlarda SystemUI, One UI Home, Samsung Capture ve kullanıcı arayüzüne sahip sistem uygulamalarına cam efekti uygulayan bir Vector / libxposed modülüdür. Hızlı Panel, bildirimler ve kilit ekranı, ses paneli, ana ekran klasörleri ile alt çubuk (dock) ve ekran yakalama kontrolleri bağımsız olarak açılıp kapatılabilir.

## Uyumluluk

Android 15 (API 35) ve üzeri `arm64-v8a` Galaxy cihazlarda çalışır (`targetSdk 37`). Çalışma zamanında her hedef uygulamanın sınıflarını, yöntemlerini ve alanlarını dinamik olarak doğrular; yalnızca uyumluluk koşulları sağlanan efektleri uygular.

**Android 15 (One UI 7, Beta) ve sonraki sürümlerde** One UI Home alt çubuğuna (dock), klasörlerine ve uzun basma menüsü dâhil diğer menülerine cam efekti uygulayabilirsiniz. Cam efekti Edge paneli ayarlarında, SystemUI ve Samsung Capture'da da kullanılabilir. Diğer sistem uygulamalarını toplu olarak kapsama ekleyebilirsiniz (One UI 7 desteği Beta aşamasındadır).

Alt çubuk kendi yöntem imzalarını ayrı doğruladığından diğer ana ekran efektleri kullanılamadığında bile çalışabilir. Uygulama açma, kapatma ve geçiş animasyonları sırasında alt çubuğun cam arka planı duvar kağıdının yakınlaşma ve kayma hareketlerini akıcı biçimde takip eder.

## Desteklenen diller

Uygulama arayüzü **10 dili** destekler:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`) ve Español (`es`).

Varsayılan olarak cihaz dili kullanılır. Android 13 ve üzeri sürümlerde **Ayarlar → Uygulamalar → Galaxy Glass Tools → Dil** üzerinden yalnızca bu uygulama için dil seçilebilir.

## Kurulum ve yapılandırma

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest) üzerinden imzalı yayın APK'sını yükleyin. Modülü etkinleştirmeden önce de uygulama içinde cam efektini önizleyebilirsiniz.
2. Eski sürümlerden geçiş yapıyorsanız One UI Home Tweaks'i 0.21.52, Galaxy Capture Tools'u 0.4.15 veya üzerine güncelleyin; önceki cam ayarları bir defaya mahsus aktarılır.
3. Vector veya başka bir libxposed API 102 yöneticisinde Galaxy Glass Tools'u etkinleştirin ve gerektiği şekilde SystemUI, One UI Home ile Samsung Capture'ı seçin.
4. **Hedefler** sekmesinde istediğiniz özellikleri açın. Diğer sistem uygulamalarını da eklemek için **Tüm sistem uygulamalarını kapsama ekle** seçeneğine dokunup yöneticide onaylayın.
5. Etkilenen uygulamaları yeniden açın veya SystemUI ve One UI Home süreçlerini yeniden yükleyin.

## Sistem uygulaması kapsamı

Standart araç çubukları, sekmeler, arama çubukları, gezinme, kartlar, iletişim kutuları, açılır pencereler ve alt sayfalar desteklenir. Paylaşım sayfası, Samsung Klavye arka planı ve önerileri ile ön yüklü Chrome araç çubuğu için özel işleme desteği vardır. DeX başlık çubukları SystemUI kapsamına dahildir.

Toplu seçim, arayüzsüz sistem artalan süreçlerini ve Google Play Store ile Google Play Hizmetleri gibi bazı Google uygulamalarını atlar. Bunları Vector'da elle eklerseniz Galaxy Glass Tools, Play Integrity veya root/Zygisk algılamasının etkilenebileceği konusunda uyarır.

Bu uygulamalarda efekti sürdürmek için **Cam efektini kullanmaya devam et** seçeneğini, listelenen uygulamaları tek dokunuşla kaldırmak için iletişim kutusundaki veya **Hedefler** sekmesindeki uyarı kartında bulunan **Kapsamdan çıkar** düğmesini kullanın.

Modül, Chrome işleyicileri gibi yalıtılmış süreçlerden ve Google Play Hizmetleri'nin arayüzsüz alt süreçlerinden (ör. `:unstable`) otomatik olarak ayrılır. İş profili için o profilin sistem uygulamalarını Vector kapsamına ayrı ekleyin. Kimlik doğrulama ekranları, korumalı pencereler ve parola girişindeki klavye yerel görünümünü korur.

## Yönetim sekmesi

- **Bileşenleri yeniden yükle** — Root izniyle One UI Home ve Samsung Capture ayrı ayrı yeniden yüklenebilir. Ana ekran hemen açılır; Samsung Capture bir sonraki ekran görüntüsü veya kayıtta başlar (kayıt/ekran paylaşımı sırasında yeniden yüklenemez).
- **Material You** — Material 3 Dynamic Color ile renkleri duvar kağıdına uydurur; kapalıysa veya desteklenmiyorsa standart mavi tema kullanılır.
- **Açık kaynak lisansları** — [Uygulama lisansını](../LICENSE) ve [üçüncü taraf kütüphane lisanslarını](../THIRD_PARTY_NOTICES.md) tek ekranda arayıp tam metni kopyalayabilirsiniz.
- **Çökme korumasını sıfırla** — Tüm hedef uygulamaların engelini elle kaldırır; ardından hedef uygulamaları yeniden açın veya süreçleri yeniden yükleyin.

## Çökme koruması, güç tasarrufu ve performans

CrashGuard, başlatma hemen sonrasında art arda çöken süreçlerde hook'ları otomatik duraklatır (arka plan ANR'leri sayılmaz) ve modül ya da hedef uygulama sürümü değiştiğinde otomatik sıfırlanır.

Ekran sabit kaldığında canlı arka plan yakalama aralığı güç tasarrufu için kademeli olarak 1 saniyeye kadar uzatılır.

Hızlı Panel kutucukları (QuickTiles) gibi hedefler DexKit ile dinamik olarak bulunur ve bellek ile diskte önbelleğe alınır. Yayın derlemeleri R8 ile DEX belleğini azaltır, kullanılmayan kaynak ve meta verileri temizler, `localeFilters` ile yalnızca 10 dili içerir ve yerel kütüphaneleri `arm64-v8a` ile sınırlar.

## Geliştirme ve lisans

Mimari ve derleme ayrıntıları için [Geliştirici kılavuzu](development.md) belgesine bakın.

[MIT License](../LICENSE) ile lisanslanmıştır. Bağımlılık lisansları için [üçüncü taraf bildirimlerine](../THIRD_PARTY_NOTICES.md) bakın.

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
