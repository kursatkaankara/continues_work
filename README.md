# Continue Watch

Mac'te izlediğin YouTube videosuna telefonda kaldığın saniyeden devam etmeni sağlayan bir **odak oynatıcısı**. Bir macOS ve bir Android uygulamasından oluşur.

- **Sadece senkronizasyon.** Öneri, ana sayfa ya da arama yoktur. Yalnızca seçtiğin video veya oynatma listesi oynar.
- **Odak kilidi.** Bir oturum başladığında:
  - Tek video seçtiysen o video bitene kadar başka video açılamaz.
  - Oynatma listesi seçtiysen liste bitene kadar başka video açılamaz.
  - Kilit eşleşmiş tüm cihazlarda aynı anda geçerlidir.
- **Kesintisiz geçiş.** Bir cihazda oynatmaya başlayınca diğeri kendini duraklatır. Diğer cihazda **Burada devam et** ile aynı saniyeden devam edersin.
- **Varsayılan hız.** Her cihazda Ayarlar'dan bir varsayılan oynatma hızı seçilir (ör. 1,5x). Yeni başlattığın video doğrudan o hızla oynar.
- **Ana ekran widget'ı (Android).** Kaldığın sahnenin resmini, videonun adını ve konumunu gösterir. Dokununca video telefonda kaldığı yerden hemen başlar.
- **Uçtan uca şifreli.** Cihazlar arasındaki tüm veri AES-256-GCM ile şifrelenir. Anahtar yalnızca eşleştirme kodunda bulunur. Hesap ve sunucu kurulumu gerekmez.

## İndirme

Son sürümler [Releases](../../releases/latest) sayfasındadır. Her yeni sürüm GitHub Actions tarafından otomatik derlenir.

| Cihaz | Dosya |
| --- | --- |
| macOS 13 ve üstü (Apple Silicon ve Intel) | `ContinueWatch-mac-<sürüm>.dmg` (ya da `.zip`) |
| Android 8.0 ve üstü | `ContinueWatch-android-<sürüm>.apk` |

### Mac kurulumu

DMG'yi aç ve *Continue Watch*'u *Applications* klasörüne sürükle.

Uygulama ücretli bir Apple geliştirici sertifikasıyla imzalanmadığı için ilk açılışta macOS uyarı verir. Uygulamaya sağ tıklayıp **Aç**'ı seç ya da *Sistem Ayarları → Gizlilik ve Güvenlik → Yine de Aç* yolunu kullan. Bunlar işe yaramazsa:

```bash
xattr -dr com.apple.quarantine "/Applications/Continue Watch.app"
```

### Android kurulumu

1. APK'yı telefona indirip aç.
2. İstenirse "bilinmeyen kaynaklardan yükleme" iznini ver.

Sonraki sürümler aynı anahtarla imzalandığı için eskisinin üzerine kurulur. Eşleşme ve geçmiş korunur.

## Kullanım

1. **Eşleştir (bir kez yapılır).**
   - Mac'te **Ayarlar → Eşleştirme kodu oluştur**'a bas.
   - Telefonda **Ayarlar → QR kodu tara** ile Mac ekranındaki kodu okut.
   - Kod elle de girilebilir (`XXXXX-XXXXX-XXXXX-XXXXX`). Kod telefonda da oluşturulabilir.
2. **Oturum başlat.**
   - Herhangi bir cihazda bir YouTube video ya da oynatma listesi linki yapıştır ve **Başlat**'a bas.
   - Mac'te linki pencereye sürükleyebilirsin.
   - Telefonda YouTube uygulamasında **Paylaş → Continue Watch ile izle** seçeneğini kullanabilirsin.
3. **Cihaz değiştir.** Diğer cihazda **Burada devam et**'e bas.
   - Oynatma, aynı videonun tahmini güncel saniyesinden başlar.
   - Önceki cihaz kendini duraklatır.
   - Mac uyku moduna geçtiğinde ya da kapatıldığında konumu kaydeder.
4. **Liste ilerlemesi.**
   - Bir videonun %90'ı izlendiğinde video "izlendi" sayılır.
   - Liste ekranı yalnızca bilgi içindir. Sadece önceki ve sonraki videoya geçilebilir.
   - Oynatılamayan (gömülmesi kapalı) bir video **Atla** ile geçilebilir.
5. **Acil çıkış.** **Oturumu zorla bitir…** seçeneği vardır ve `bitir` yazmanı ister. Bilerek zahmetli tutuldu.
6. **Varsayılan hız.**
   - Mac: **Ayarlar → Oynatma → Varsayılan hız**. Android: **Ayarlar → Varsayılan oynatma hızı**.
   - Ayar her cihazda ayrı saklanır. Video o cihazda her başladığında (yeni video, uygulamayı açınca kaldığın yer, **Burada devam et**, widget, listedeki sonraki video) bu hızla oynar. Ayarı değiştirince çalan video da hemen bu hıza geçer.
   - İzlerken hızı YouTube oynatıcısının ⚙ menüsünden değiştirirsen bu seçim oturum bitene kadar geçerli olur. Diğer cihazda devam edince ve sonraki videolarda da aynı hız kullanılır. Yeni oturum yine varsayılan hızla başlar.
   - 1x dışındaki hız oynatıcının altında gösterilir.
7. **Android widget'ı ("Kaldığın yer").**
   - Telefonda **Ayarlar → Ana ekrana ekle**'ye bas. Ya da ana ekranda boş bir yere uzun bas → **Widget'lar → Continue Watch**.
   - Widget kaldığın sahnenin resmini gösterir. Mac'te izlerken Mac 20 sn'de bir sahnenin küçük bir görüntüsünü (şifreli) gönderir. Telefonda izlerken telefon kendi görüntüsünü alır. Sahne görüntüsü yoksa videonun YouTube küçük resmi kullanılır.
   - Widget'a dokununca uygulama açılır, en güncel konumu alır ve videoyu bu telefonda kaldığı saniyeden başlatır.
   - Uygulama kapalıyken widget, Android'in izin verdiği sıklıkta (yaklaşık 15 dakikada bir) arka planda güncellenir. Uygulamayı açıp kapatınca hemen güncellenir. Dokunduğunda her zaman en güncel konumdan devam eder.

Oturum sürerken:

- Bitiş ekranında başka bir videoya tıklarsan oturumdaki video geri yüklenir.
- YouTube'a giden linkler açılmaz.
- Oturum dışında hiçbir şey oynatılamaz.

## Nasıl çalışır?

```
 Mac (SwiftUI + WKWebView)                         Android (Compose + WebView)
 ┌──────────────────────┐   şifreli durum belgesi  ┌──────────────────────┐
 │ YouTube IFrame API   │ ◀──────────────────────▶ │ YouTube IFrame API   │
 │ Coordinator (Swift)  │   MQTT / WebSocket (TLS) │ Coordinator (Kotlin) │
 └──────────────────────┘   2 genel broker, retain └──────────────────────┘
```

- **Oynatıcı.** İki uygulama da aynı `shared/player.html` köprüsünü kullanarak resmi YouTube IFrame Player API'yi gömer.
- **Senkronizasyon.** İki genel MQTT sunucusu (EMQX ve HiveMQ) üzerinden yapılır. Varsayılan olarak ikisi aynı anda kullanılır, biri çökerse diğeri devam eder.
  - Son durum "retained" mesaj olarak saklanır. Ayrıca bir cihaz çevrimiçi olduğunda diğeri durumu ona yeniden gönderir. Böylece sonradan açılan cihaz, sunucu saklı mesajı iletmese bile kaldığı yeri hemen öğrenir.
  - Sunucular yalnızca şifreli baytları görür. Konu adı, koddan türetilmiş anlamsız bir değerdir.
  - Sunucu listesi Ayarlar'dan değiştirilebilir. Kendi mosquitto sunucunu da kullanabilirsin.
- **Sahne görüntüsü.** Oynatıcının görüntüsü alınır, siyah bantlar kırpılır ve en çok 640 piksel genişliğinde bir JPEG olarak aynı şifreli kanaldan gönderilir. Karanlık veya boş kareler (yükleniyor, reklam arası) atlanır.
- **Çakışma çözümü.** Lamport saatli tek bir durum belgesi kullanılır. İzlenen videolar birleştirilir. Biten oturum yeniden açılmaz. "Burada devam et" ile oynatmayı devralan cihaz, karşı cihazın aynı anda gönderdiği ilerleme bilgisine karşı kazanır.

Ayrıntılı protokol: [`protocol/PROTOCOL.md`](protocol/PROTOCOL.md).

## Depo yapısı

| Klasör | İçerik |
| --- | --- |
| `shared/player.html` | YouTube IFrame köprüsü (iki uygulama da kullanır) |
| `protocol/` | Protokol belgesi, test vektörleri ve onları üreten betik |
| `android/core` | Saf Kotlin/JVM çekirdek: MQTT, şifreleme, durum birleştirme, Coordinator ve testleri |
| `android/app` | Jetpack Compose uygulaması |
| `mac/Sources/SyncCore` | Çekirdeğin Swift portu |
| `mac/Sources/ContinueWatch` | SwiftUI uygulaması |
| `mac/Tests` | Swift testleri |
| `ci/` | CI yardımcıları: mosquitto ayarı, duman testleri, sürüm notları |
| `.github/workflows/build.yml` | Derleme, test ve sürüm yayınlama |

## Derleme

**Android** (JDK 17 ve Android SDK gerekir):

```bash
cd android && ./gradlew :core:test :app:assembleRelease
```

**macOS** (Xcode 15 ve üstü):

```bash
cd mac && swift test && scripts/build-app.sh
```

Çıktılar `mac/dist` klasörüne yazılır.

Entegrasyon testleri gerçek bir sunucuya karşı çalışır. Testleri çalıştırmadan önce `CW_MQTT_TEST_URLS` ortam değişkenini ayarla:

```bash
export CW_MQTT_TEST_URLS=ws://127.0.0.1:9001
```

### İmzalama anahtarı

Android sürümleri, depodaki `android/keystore/continuewatch.jks` ile imzalanır. Böylece güncellemeler birbirinin üzerine kurulabilir. Bu anahtar herkese açıktır.

Kendi anahtarını kullanmak için depoya şu Actions secret'larını ekle:

- `CW_KEYSTORE_BASE64`: keystore dosyasının base64 hâli
- `CW_KEYSTORE_PASSWORD`
- `CW_KEY_ALIAS`
- `CW_KEY_PASSWORD`

Anahtar değişirse telefondaki eski sürümü bir kez kaldırman gerekir.

### Sürümler

Varsayılan dala (default branch) yapılan her push şu adımları tetikler:

1. Testler ve derleme.
2. `v1.0.<çalıştırma no>` etiketiyle yeni bir GitHub Release.

*Actions → Build & Release → Run workflow* ile elle de tetiklenebilir.
