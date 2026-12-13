Continue Watch __VERSION__: Mac ile Android arasında YouTube izleme senkronizasyonu.

## Bu sürümde

- **Varsayılan oynatma hızı (Mac ve Android):** Ayarlar'dan seç; yeni başlattığın videolar doğrudan o hızla oynar. Diğer cihazda devam edince hız korunur.
- **Android ana ekran widget'ı "Kaldığın yer":** Kaldığın sahnenin resmini gösterir, dokununca video telefonda kaldığı saniyeden başlar. Telefonda **Ayarlar → Ana ekrana ekle** ile eklenir. Mac'teki sahne resmini alabilmek için Mac uygulamasını da güncelle.

## İndir

| Cihaz | Dosya |
| --- | --- |
| macOS 13+ (Apple Silicon ve Intel) | `ContinueWatch-mac-__VERSION__.dmg` (ya da `.zip`) |
| Android 8.0+ | `ContinueWatch-android-__VERSION__.apk` |

## Kurulum

**Mac:** DMG'yi aç, *Continue Watch*'u *Applications* klasörüne sürükle. Uygulama Apple tarafından imzalanmadığı için ilk açılışta macOS uyarı verir. Uygulamaya sağ tıklayıp **Aç**'ı seç (ya da *Sistem Ayarları → Gizlilik ve Güvenlik → Yine de Aç*). Olmazsa Terminal'de şunu çalıştır:

```
xattr -dr com.apple.quarantine "/Applications/Continue Watch.app"
```

**Android:** APK'yı telefona indirip aç. İstenirse tarayıcıya ya da dosya yöneticisine "bilinmeyen uygulamaları yükleme" izni ver. Yeni sürümler eskisinin üzerine kurulur, eşleşme ve geçmiş korunur.

## İlk kullanım

1. Mac'te **Ayarlar → Eşleştirme kodu oluştur**.
2. Telefonda **Ayarlar → QR kodu tara** ile Mac'teki kodu okut.
3. Bir cihazda YouTube linkini yapıştır ve **Başlat**'a bas. Diğer cihazda **Burada devam et** ile aynı saniyeden devam et.

Ayrıntılar için depodaki README'ye bak.
