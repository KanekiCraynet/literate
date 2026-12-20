# Literate workflow architecture (20 Dec 2026)

```mermaid
flowchart TD
    DEV[Kayla: kode + PR] --> IB[InstaBox: build debug, unit test, lint]
    IB -->|hijau| CR[CodeRabbit review manual]
    CR --> CI[GitHub CI: lint, test, CodeQL]
    CI --> M[Merge main]
    M --> REL[GitHub Release: signing secret di environment]
    REL --> APK[APK publik]
    APK --> HP[Uji HP: izin, folder, age gate, DNS]
    HP -->|temuan| DEV
```

## Pembagian mesin
- InstaBox free: assembleDebug, testDebugUnitTest (Robolectric), lintDebug.
  Cache Gradle hangat di /data, SDK di /data/android-sdk.
- GitHub Actions: CI resmi tiap PR, CodeQL, release bertanda tangan.
  Instrumented test di sini bila ditambah (runner punya KVM).
- HP Dzakri: perilaku platform yang tidak bisa dipalsukan.

## Aturan
- Signing secret tidak pernah keluar GitHub environment.
- PR kecil terpisah per fitur, CodeRabbit ditrigger manual (repo <10 bintang).
- Merge hanya CI hijau + review bersih.
- Rilis publik dengan link langsung arm64 di pesan selesai.
- Data: Room per domain (progress, bookshelves), JSON legacy diimpor sekali.
- Jaringan: OkHttp + DoH fondasi berikutnya, Coil di atasnya.
