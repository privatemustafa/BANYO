# tonea · altyapı

```
 telefon (tonea)                       Railway                         Cloudflare
 ┌───────────────┐   HTTPS + Firebase  ┌──────────────────────┐        ┌───────────────────────┐
 │ düzenleme      │ ───── kimlik ─────▶ │ tonea-api (Node)     │        │ DNS: api.<alan-adı>   │
 │ telefonda      │                     │  /v1/backup/*        │──imza─▶│ R2 bucket             │
 │                │ ◀── imzalı URL ──── │  /v1/devices         │        │  users/<uid>/photos   │
 │ yedek dosya    │ ─────── PUT ───────────────────────────────────────▶│  users/<uid>/presets  │
 └──────┬────────┘                     │  /v1/entitlement     │        └───────────────────────┘
        │                              │  /admin/push         │
        │ bildirim + uzaktan ayar      │  Postgres (Railway)  │
        ▼                              └─────────┬────────────┘
 Firebase: Auth · Cloud Messaging · Remote Config ◀┘ (servis hesabı)
```

## Kim ne yapıyor

| Servis | Görevi |
|---|---|
| **Firebase Auth** | Giriş (Apple / Google). Sunucu her istekte kimliği doğrular. |
| **Firebase Cloud Messaging** | Bildirimler: yeni look drop'u, güncelleme. `/admin/push` ile herkese ya da dile göre gönderilir. |
| **Firebase Remote Config** | Uygulamayı güncellemeden değiştirilen ayarlar (aşağıdaki anahtarlar). |
| **Railway** | `server/` klasöründeki API ve Postgres veritabanı. |
| **Cloudflare DNS** | `api.<alan-adı>` → Railway. |
| **Cloudflare R2** | Yedekler. Her müşteri yalnızca `users/<kendi-uid>/` altını görebilir; dosyalar telefondan doğrudan R2'ye, 10 dakika geçerli imzalı bağlantıyla gider. Fotoğraf Railway'den geçmez. |

Düzenleme yine tamamen telefonda yapılır. Sunucuya yalnızca kullanıcı "yedekle" derse dosya gider.

## Senin açman gereken hesaplar (sırayla)

1. **Alan adı** (örn. tonea.app, müsaitse) → Cloudflare'e ekle.
2. **Firebase** → yeni proje "tonea".
   - Android uygulaması ekle: paket adı `com.mustafagumus.colorby` → `google-services.json` dosyasını indir.
   - iOS uygulaması ekle: bundle id `com.mustafagumus.colorby` → `GoogleService-Info.plist` dosyasını indir.
   - Authentication → Apple ve Google girişini aç. Cloud Messaging ve Remote Config'i aç.
   - Project settings → Service accounts → "Generate new private key" → JSON dosyası.
3. **Railway** → GitHub ile giriş → New Project → Deploy from GitHub → `privatemustafa/BANYO`.
   - Root directory: `server`
   - New → Database → PostgreSQL (DATABASE_URL kendiliğinden gelir).
   - Variables: `.env.example` içindekiler.
   - Settings → Networking → Custom domain: `api.<alan-adı>`.
4. **Cloudflare R2** → bucket `tonea-backups` (herkese açık değil).
   - "Manage R2 API tokens" → Object Read & Write, sadece bu bucket → Access Key + Secret → Railway'e.
   - CORS: `PUT, GET` izinli, `Content-Type` başlığı izinli.

Bu dosyalar ve anahtarlar bana değil, doğrudan ilgili yere gider: JSON/plist dosyalarını repoya koymadan önce bana yaz, nereye nasıl konacağını birlikte yaparız. Gizli anahtarları sohbete yapıştırma.

## Remote Config anahtarları

| Anahtar | Varsayılan | Ne değişir |
|---|---|---|
| `trial_days` | 3 | Ücretsiz deneme süresi |
| `frame_free_quota` | 5 | Basic'te aylık çerçeve hakkı |
| `price_monthly` / `price_yearly` / `price_life` | $4.99 / $39.99 / $99.99 | Ekranda görünen fiyat (asıl fiyat mağazada) |
| `announcement_tr` / `announcement_en` | boş | Galeride kısa duyuru |
| `min_version` | 0 | Bundan eski sürüme "güncelle" der |

Uygulama bu değerleri `window.TONEA_RC` olarak okuyor; Firebase bağlanınca telefon bunları oradan dolduracak.

## Sıradaki adımlar

1. Hesaplar açılınca: Android/iOS'a Firebase SDK (giriş, bildirim, Remote Config).
2. Ayarlar → "Hesap ve yedek": giriş, yedekle, geri yükle, sil.
3. Play Billing + StoreKit ve `/v1/entitlement/verify` (mağaza makbuzu sunucuda doğrulanır).
