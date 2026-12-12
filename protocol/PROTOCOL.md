# Continue Watch senkronizasyon protokolü (v1)

Bu belge macOS ve Android uygulamalarının birbiriyle nasıl konuştuğunu tanımlar.
İki uygulama da aynı kuralları uygular; `test-vectors.json` iki tarafın
testlerinde ortak beklenen değerler olarak kullanılır (`gen_vectors.py` üretir).

## 1. Eşleştirme kodu

* Alfabe: `23456789ABCDEFGHJKLMNPQRSTUVWXYZ` (32 karakter; `0 1 I O` yok).
* Uzunluk: 20 karakter (100 bit rastgelelik). Gösterim: `XXXXX-XXXXX-XXXXX-XXXXX`.
* Normalleştirme: boşluk ve `-` silinir, **dil bağımsız** büyük harfe çevrilir
  (Türkçe `i → İ` dönüşümü yapılmaz). Sonuç 20 karakter değilse ya da alfabe
  dışı karakter içeriyorsa geçersizdir.
* QR içeriği: `cwatch://pair?code=<KOD>` (isteğe bağlı `&brokers=<url1>,<url2>`).

## 2. Anahtar ve konu (topic) türetme

```
key     = SHA256("cwsync-v1-key|"   + KOD)            -> 32 bayt (AES-256)
topicId = hex(SHA256("cwsync-v1-topic|" + KOD))[0:32]
```

## 3. Şifreli zarf

Her MQTT yükü (payload) ikili veridir:

```
0x01 | nonce (12 bayt, rastgele) | AES-256-GCM(ciphertext || tag(16))
```

AAD kullanılmaz. Çözülemeyen mesajlar sessizce yok sayılır.

## 4. Taşıma: MQTT 3.1.1 / WebSocket (wss)

Varsayılan olarak iki herkese açık broker'a **aynı anda** bağlanılır; mesajlar
ikisine de yayınlanır (biri çökerse diğeri çalışmaya devam eder):

* `wss://broker.emqx.io:8084/mqtt`
* `wss://broker.hivemq.com:8884/mqtt`

WebSocket alt protokolü `mqtt`. Clean session, keep-alive 30 sn.
Ayarlardan kendi broker'ınız girilebilir (her iki cihaz aynı listeyi kullanmalı).

| Konu | Retained | QoS | İçerik |
|---|---|---|---|
| `cwsync/v1/<topicId>/state` | evet | 1 | `StateDoc` |
| `cwsync/v1/<topicId>/presence/<deviceId>` | evet | 1 | `PresenceDoc` (LWT: `online=false`) |

Abonelik: `cwsync/v1/<topicId>/#`.

## 5. Belgeler

```jsonc
// StateDoc – tek bir son-yazan-kazanır belgesi
{
  "v": 1,
  "rev": 42,                 // Lamport saati
  "origin": "mac-1234",      // yazan cihaz
  "session": {               // null => oturum yok
    "id": "uuid",
    "kind": "video" | "playlist",
    "title": "…",
    "playlistId": "PL…",     // sadece playlist
    "items": ["videoId", …], // oynatma sırası
    "watched": [0, 2],       // izlenen/atlanan indeksler (birleşim ile birleşir)
    "status": "active" | "completed" | "ended",
    "createdAt": 1765500000000
  },
  "playback": {
    "index": 1, "position": 123.5, "duration": 600,
    "playing": true, "rate": 1.25,
    "at": 1765500123000,     // position'ın ölçüldüğü an (gönderenin saati, ms)
    "device": "mac-1234", "deviceName": "MacBook"
  }
}

// PresenceDoc
{ "device": "android-77", "name": "Pixel", "platform": "android", "online": true, "at": 1765500000000 }
```

Bilinmeyen alanlar yok sayılır (ileri uyumluluk).

## 6. Birleştirme kuralları

* Sıralama `(rev, origin)` ikilisiyle yapılır; büyük olan kazanır.
* Her cihaz bir Lamport saati tutar: gelen her belgede `clock = max(clock, rev)`,
  her yerel değişiklikte `clock += 1; rev = clock`.
* **Devralma sıçraması:** oynatmayı bu cihaza taşıyan değişiklik (önceki
  `playback.device` başka bir cihaz) `clock += 10` ile yazılır. Böylece eski
  sahibin o anda yolda olan birkaç belgesini (10 sn'lik nabız, atlama, ...) geçer.
  Yoksa eşit `rev`'de `origin` sıralaması devralmayı sessizce geri alabilir.
* Gelen belge yereldekinden **yeniyse** kabul edilir. Oturum kimliği aynıysa
  `watched` kümeleri birleştirilir, boş başlık yerine bilinen başlık korunur ve
  durum geri gitmez (`completed`/`ended` tekrar `active` olmaz).
* Gelen belge **eskiyse** de aynı oturum bilgisi yerel belgeye birleştirilir.
* Birleştirme sonucu, gönderenin yayınladığı belgeden (veya eski belge
  durumunda yereldekinden) farklıysa sonuç yeni bir `rev` ile yeniden yayınlanır.
  Böylece tüm cihazlar tek bir belgede buluşur. Fark yoksa ve gelen belge eskiyse,
  yerel belge kısa bir gecikmeyle yeniden yayınlanır (broker'daki retained kopyayı
  onarır).
* Bağlanınca önce retained mesaj beklenir (~2 sn); hiç gelmezse yerel belge yayınlanır.
* Bir eşten yeni bir `online` varlık mesajı gelince yerel belge (aynı gecikmeyle)
  yeniden yayınlanır. Bazı genel broker'larda retained teslimatı güvenilmez
  olduğundan yeni bağlanan cihaz durumu böylece canlı yayından da alır.

## 7. Odak kilidi

* `session.status == "active"` iken **hiçbir cihaz** yeni oturum başlatamaz.
* Oturum, son öğe bittiğinde (`ENDED`) `completed` olur; ancak o zaman yeni
  video/oynatma listesi açılabilir.
* Oynatıcı içinde başka bir videoya geçilirse (bitiş ekranı vb.) uygulama
  oturumdaki videoyu geri yükler. Oynatıcının dışına gezinme engellenir.
* Yerleştirmeye kapalı/silinmiş videolarda kullanıcı "Atla" diyebilir (izlendi sayılır).
* Acil durum çıkışı: "Oturumu zorla bitir" (`ended`), onay için `bitir` yazmak gerekir.

## 8. Devir (handoff)

* Oynatan cihaz "sahip"tir (`playback.device`). Oynarken 10 sn'de bir ve her
  olayda (oynat/duraklat/atlama/hız/video değişimi) yayın yapar.
* Başka cihaz oynatmaya başlarsa (`playing=true`, yeni `rev`) önceki cihaz
  kendini duraklatır ve "X cihazında oynatılıyor" gösterir.
* Konum tahmini: `position + min(now - at, 15 sn) * rate` (oynuyorsa).
  `now - at > 30 sn` ise yayın bayat kabul edilir (cihaz kapanmış olabilir).
* Uygulama arka plana geçince/kapanınca yerel oynatma duraklatılır ve son konum yayınlanır.

## 9. Oynatıcı köprüsü (`shared/player.html`)

Sayfa `https://<uygulama-kimliği>` taban adresiyle yüklenir; YouTube bunu
gömme kaynağı (origin/referrer) olarak kullanır.

native → JS: `cw.cue(id, t)`, `cw.load(id, t)`, `cw.play()`, `cw.pause()`,
`cw.seek(t)`, `cw.stop()`, `cw.rate(r)`, `cw.snap()`, `cw.resolvePlaylist(listId, req)`.

JS → native (JSON metin):

| `t` | alanlar |
|---|---|
| `ready` | – |
| `state` / `tick` | `s` (YT durum kodu), `id`, `time`, `dur`, `rate` |
| `meta` | `id`, `title`, `author` |
| `error` | `code`, `id` |
| `playlist` | `req`, `ids[]`, `err` |
| `apiError` | – (IFrame API yüklenemedi) |
| `log` | `msg` |
