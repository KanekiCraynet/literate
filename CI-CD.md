# CI/CD — LITERATE

Dokumen ini menjelaskan CI/CD hasil redesign (branch `redesign/ci-cd`).
Workflow lama `build-apk.yml` sudah dihapus dan diganti `release.yml`.

## Ringkasan

| Workflow | File | Pemicu | Tugas |
| --- | --- | --- | --- |
| PR CI | `.github/workflows/pr-check.yml` | Pull request dan push ke `main`/`master` | Pin-check + lint + unit test + build debug (paralel) |
| Release CI | `.github/workflows/release.yml` | Tag `v*` dan `workflow_dispatch` | Build release (signed) + publikasi GitHub Release + retensi |
| Dependabot | `.github/dependabot.yml` | Mingguan, Senin 03:00 WIB | Update dependency Gradle + GitHub Actions |

Prinsip redesign:

- **Rilis hanya dari tag.** Push ke `main` tidak lagi membuat rilis.
- **Tidak ada secret = gagal cepat (fail-fast).** Tidak ada keystore yang
  dibuat otomatis, tidak ada password fallback di workflow.
- **Least privilege.** Default `contents: read`; hanya job `release` dan
  `cleanup` yang mendapat `contents: write`. Hanya job `build` yang menyentuh
  secret. Token yang dipakai adalah `GITHUB_TOKEN` bawaan — tidak butuh PAT.
- **Reproducible.** Semua action di-pin ke SHA commit penuh, bukan tag mayor.
- **Retensi terbatas.** 5 rilis terakhir dipertahankan; yang lebih lama
  dihapus otomatis.

## PR CI (`pr-check.yml`)

- Trigger: `pull_request` ke `main`/`master`, dan `push` ke `main`/`master`.
- Permissions: `contents: read`. **Tidak memakai secret apa pun** — PR dari
  fork menjalankan gate yang persis sama dengan PR dari branch.
- Concurrency: push baru ke PR/branch yang sama membatalkan run lama
  (`cancel-in-progress: true`).
- Empat job berjalan **paralel**, semuanya blocking:

| Job | Timeout | Perintah | Catatan |
| --- | --- | --- | --- |
| `pin-check` | 5 mnt | (script Python) | Menggagalkan PR bila ada action yang tidak ter-pin SHA penuh |
| `lint` | 15 mnt | `./gradlew :app:lintDebug` | Laporan lint di-upload sebagai artifact bila gagal (retensi 7 hari) |
| `test` | 20 mnt | `./gradlew :app:testDebugUnitTest` | Laporan test di-upload bila gagal (retensi 7 hari) |
| `build` | 30 mnt | `./gradlew :app:assembleDebug` | Membuktikan PR bisa dikompilasi dan di-package |

- **Repo saat ini nol test**, jadi job `test` lolos secara vakum hari ini.
  Job ini harus tetap blocking — ia menjadi gate nyata begitu test pertama
  mendarat. Jangan dihapus "karena tidak melakukan apa-apa".
- **Sengaja tidak ada ktlint / detekt.** Kedua plugin itu tidak dikonfigurasi
  di `build.gradle.kts`, jadi menambahkannya di sini butuh perubahan
  build-script (di luar cakupan redesign workflow) dan akan menggagalkan
  semua PR atas pelanggaran gaya yang tidak pernah dipenuhi codebase.
  Bila diperkenalkan nanti: tambah sebagai job non-blocking dulu, perbaiki
  backlog, baru jadikan blocking. Android Lint sudah mencakup pemeriksaan
  statis bernilai tertinggi (pemakaian API, resource, manifest) tanpa
  konfigurasi tambahan.
- Cache Gradle bersifat read-only untuk event `pull_request` (PR, termasuk
  fork, tidak menulis ke cache bersama).
- Semua action di-pin SHA (checkout v4, setup-java v4, setup-gradle v6.4.1,
  upload-artifact v4, download-artifact v4, softprops/action-gh-release v2).
  Job `pin-check` di PR CI menggagalkan PR bila ada action yang tidak
  ter-pin.

## Cara merilis

Rilis dibuat dengan membuat tag `vX.Y.Z` dari commit di `main` yang sudah
lolos PR CI:

```bash
git checkout main
git pull origin main
git tag v1.2.0
git push origin v1.2.0
```

Tag `v*` memicu Release CI: build release yang ditandatangani (signed)
dengan keystore rilis, lalu GitHub Release dibuat otomatis dengan APK dan
AAB sebagai asset.

> **Jangan membuat tag dari commit yang belum di-review / belum lolos PR CI.**
> Tag adalah pemicu rilis — sekali di-push, APK akan dibangun dan
> dipublikasikan.

Cara kedua: **manual dispatch** dari tab Actions → workflow "Release" →
"Run workflow", isi `tag` (wajib, format `vX.Y.Z`) dan `ref` (branch/commit
yang dibangun; default `main`). Dispatch membuat tag itu sendiri bila belum
ada (GitHub Release dibuat dengan `tag_name` tersebut).

> **Keamanan dispatch:** `ref` menentukan kode apa yang dibangun,
> sedangkan `tag` menentukan nama/versi rilis. Bila `ref` dikosongkan,
> workflow membangun dari tag itu sendiri (disarankan). Nilai `ref` lain
> hanya boleh `main`, `master`, atau tag `vX.Y.Z` — workflow menolak
> branch lain yang belum direview. Bila ragu, rilis dengan push tag saja.

### Skema versi

Versi diturunkan dari tag itu sendiri — tidak pernah dari GitHub API atau
dari `run_number`:

- Tag harus cocok dengan `^vMAJOR.MINOR.PATCH$` (contoh `v1.2.3`).
  Tag yang tidak cocok membuat workflow gagal dengan pesan yang jelas.
- `versionName` = `MAJOR.MINOR.PATCH` (tag `v1.2.3` → `"1.2.3"`).
- `versionCode` = `MAJOR * 10000 + MINOR * 100 + PATCH`
  (tag `v1.2.3` → `10203`).
- Bila `versionCode` hasil hitungan melebihi maksimum Android
  (`2100000000`), workflow gagal.

**Batasan yang ditegakkan workflow:** skema ini monoton naik hanya selama
`MINOR` dan `PATCH` masing-masing **di bawah 100**. `v1.2.100` dan `v1.3.0`
sama-sama menghasilkan `versionCode` 10300, dan `v1.100.0` sama dengan
`v2.0.0` (20000). Workflow menggagalkan run secara eksplisit bila komponen
mana pun ≥ 100 — jangan pernah merilis versi dengan komponen ≥ 100.

Default lokal bila properti `-P` tidak diberikan (lihat
`app/build.gradle.kts`): `versionCode = 4`, `versionName = "1.0.3"`.

## Secret yang wajib di-set

Release CI membutuhkan tiga secret di **Settings → Secrets and variables →
Actions**:

| Secret | Isi |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | File keystore rilis (`literate-release.jks`) dalam bentuk base64 |
| `LITERATE_STORE_PASS` | Password keystore |
| `LITERATE_KEY_PASS` | Password key |

Cara membuat nilai base64 dari keystore yang sudah ada:

```bash
base64 -w0 app/literate-release.jks
```

Secret opsional (boleh kosong, build tetap jalan — `build.gradle.kts`
memberi default `""`): `SUPABASE_URL`, `SUPABASE_ANON_KEY`,
`GOOGLE_WEB_CLIENT_ID`.

### Bila secret kosong → build gagal cepat (fail-fast)

Job `build` memeriksa ketiga secret **sebelum** pekerjaan build apa pun.
Bila salah satu kosong, run langsung gagal dengan pesan error yang
menyebutkan secret mana yang hilang — **tidak ada** fallback password,
**tidak ada** keystore baru yang dibuat otomatis.

Konsekuensi yang harus dipahami owner:

- **Release CI tidak akan jalan** sampai ketiga secret di-set.
- Jangan pernah mengisi secret dengan password yang sudah terekspos di git
  history (lihat bagian Rotasi password di bawah).
- PR CI tidak terpengaruh — PR CI tidak memakai secret sama sekali.

## Rotasi password keystore yang terekspos

> **WAJIB sebelum rilis berikutnya.**

Password keystore lama pernah tertulis sebagai fallback di `build.gradle.kts`
dan di workflow lama pada commit-commit lama, sehingga sudah masuk git
history dan bersifat publik. Menghapus fallback dari HEAD **tidak**
menghapusnya dari history.

Langkah owner:

1. Buat password keystore + password key yang **baru dan acak**.
2. Ubah password pada keystore yang ada (`keytool -storepasswd` dan
   `keytool -keypasswd`), atau buat keystore baru.
3. Set ketiga secret di atas dengan nilai baru.
4. Catatan: password lama tetap ada di history sampai history di-purge
   (opsional, berisiko; koordinasikan bila ingin dilakukan).
5. Bila keystore diganti total (bukan hanya password), perhatikan bahwa
   Android menganggap itu aplikasi berbeda untuk update: pengguna harus
   uninstall lalu install ulang.

> Catatan: pada branch ini `app/build.gradle.kts` masih mengandung fallback
> password lama di `signingConfigs` — penghapusannya sudah disiapkan di PR
> #6 (belum merge saat dokumen ini ditulis). Workflow baru sudah bersih;
> pipeline baru sepenuhnya bersih setelah PR #6 merge. Sementara itu,
> jangan pernah menjalankan `assembleRelease` lokal tanpa env var
> `LITERATE_STORE_PASS` / `LITERATE_KEY_PASS` — build lokal tanpa env var
> akan memakai password lama yang terekspos secara diam-diam.

## Kebijakan retensi rilis

- **5 rilis terbaru dipertahankan.** Job `cleanup` (jalan setelah job
  `release` sukses) menghapus rilis dan tag yang lebih lama.
- Hanya tag yang cocok `^v\d+\.\d+\.\d+$` yang **pernah** dihapus. Tag lain
  (tag buatan tangan, penanda pra-rilis) dibiarkan apa adanya.
- Rilis draf **tidak** terhitung dalam jendela 5 — job `cleanup`
  mengabaikan draf, jadi draf manual tidak akan mendorong rilis terbit
  keluar dari jendela.
- Asset rilis (APK/AAB) hidup di GitHub Release secara permanen. Artifact
  workflow (`upload-artifact`, nama `literate-<tag>`) hanya handoff antar
  job dan backup jangka pendek — retensi **14 hari**.
- Laporan lint/test PR CI yang gagal dipertahankan **7 hari**.
- **Rilis yang dihapus dari GitHub tidak bisa diunduh lagi** dari halaman
  Releases — backup APK rilis penting di luar GitHub bila diperlukan.
- Bila dua tag di-push hampir bersamaan, dua job `cleanup` bisa berjalan
  paralel; operasinya idempotent (penghapusan ganda menghasilkan 404 yang
  ditoleransi, tag rilis yang sedang dibuat selalu dikecualikan).

## Cara rollback

Ada dua jalur, tergantung situasinya:

### 1. Rilis ulang dari tag lama (disarankan)

Bila rilis `v1.2.0` bermasalah dan `v1.1.0` terakhir diketahui baik,
buat ulang rilis dari tag lama lewat **workflow_dispatch**:

- Tab Actions → workflow "Release" → "Run workflow".
- `tag`: `v1.1.0`, `ref`: `v1.1.0` (wajib sama dengan tag — lihat
  peringatan dispatch di atas).

Ini membangun ulang kode dari tag lama dan memperbarui GitHub Release
`v1.1.0` dengan APK/AAB yang baru dibangun.

Alternatif bila tag lama masih ada: hapus tag lalu push ulang tag yang sama
— push tag memicu Release CI lagi:

```bash
git push origin :refs/tags/v1.1.0
git tag v1.1.0 <commit-yang-sama>
git push origin v1.1.0
```

> **Perhatian:** men-push ulang tag yang sudah ada di remote **tanpa
> menghapusnya dulu adalah no-op** (`Everything up-to-date`) dan tidak
> memicu workflow apa pun.

### 2. Rilis versi patch baru dari commit lama yang baik

Bila tag lama sudah terhapus oleh retensi (hanya 5 rilis dipertahankan),
buat tag baru yang menunjuk ke commit lama yang baik — dengan nomor versi
**baru**, agar `versionCode` tetap naik:

```bash
git tag v1.2.1 <commit-yang-baik>
git push origin v1.2.1
```

> **Peringatan:** jangan memakai ulang nomor versi yang sama untuk kode
> yang berbeda. Pengguna Android tidak akan menerima update bila
> `versionCode` tidak naik.

### 3. Hapus tag / rilis yang rusak

Bila sebuah tag rilis dibuat salah (misalnya dari commit yang salah) dan
belum sempat diunduh banyak orang:

```bash
# Hapus tag di remote (dan lokal)
git push origin :refs/tags/v1.2.0
git tag -d v1.2.0
# Hapus GitHub Release-nya dari halaman Releases di github.com
# (atau: gh release delete v1.2.0 --yes)
```

> **Peringatan:** menghapus tag yang sudah diunduh/dipasang pengguna tidak
> membatalkan APK yang sudah terpasang. Rollback yang benar adalah merilis
> versi baru yang baik (jalur 1 atau 2), bukan sekadar menghapus tag.

## Dependabot

- Jadwal: mingguan, Senin 03:00 WIB, untuk `gradle` (dependency aplikasi)
  dan `github-actions`, masing-masing maksimal 5 PR terbuka.
- PR Dependabot untuk GitHub Action **wajib di-pin ulang ke SHA commit
  penuh** dari versi baru sebelum di-merge — jangan pernah merge referensi
  tag (`@v4`) apa adanya, karena seluruh workflow di-pin SHA.
- Update dependency Gradle cukup di-review biasa dan butuh PR Check hijau.

## Troubleshooting

| Gejala | Penyebab umum | Perbaikan |
| --- | --- | --- |
| Release CI gagal di awal: secret kosong | Salah satu dari 3 secret belum di-set | Set ketiga secret di repo Settings → Secrets and variables → Actions, lalu buat ulang tag / jalankan ulang workflow |
| Release CI gagal: keystore tidak valid | `RELEASE_KEYSTORE_BASE64` bukan base64 dari file `.jks` yang benar, atau password salah | Regenerasi base64 dari file keystore yang benar; pastikan `LITERATE_STORE_PASS` dan `LITERATE_KEY_PASS` cocok dengan keystore |
| Release CI gagal: tag tidak cocok format | Tag bukan `vMAJOR.MINOR.PATCH` (mis. `1.2.0` tanpa `v`, atau `v1.2`) | Hapus tag, buat tag baru dengan format benar, push lagi |
| Tag di-push tapi tidak ada rilis | Tag tidak cocok pola `v*`, atau build gagal | Cek tab Actions; bila build gagal, tag tetap ada tapi tanpa rilis — perbaiki penyebabnya, hapus tag (`git push origin :refs/tags/vX.Y.Z`), buat tag ulang |
| Rilis berisi kode yang salah setelah dispatch | `ref` dispatch berisi branch yang belum direview | Workflow sekarang menolak `ref` selain `main`/`master`/tag `vX.Y.Z`; kosongkan `ref` agar membangun dari tag itu sendiri |
| PR CI gagal: lint | Ada temuan lint baru | Jalankan `./gradlew :app:lintDebug` lokal, perbaiki temuan, push lagi |
| PR CI gagal: unit test | Test gagal (repo saat ini nol test — berlaku bila test ditambahkan kemudian) | Jalankan `./gradlew :app:testDebugUnitTest` lokal, perbaiki, push lagi |
| PR CI gagal: build debug | Error kompilasi | Jalankan `./gradlew :app:assembleDebug` lokal |
| Rilis lama hilang | Retensi 5 rilis menghapus rilis/tag lama | Itu by design — backup APK penting di luar GitHub; rilis ulang dari tag/commit lama bila perlu (jalur rollback 1–2) |
| PR Dependabot Action tidak bisa di-merge apa adanya | Dependabot membuka update sebagai tag (`@v5`), workflow di-pin SHA | Pin ulang ke SHA commit penuh versi baru sebelum merge |

## Apa yang berubah vs CI lama

| Aspek | CI lama (main) | CI baru (redesign) |
| --- | --- | --- |
| Pemicu rilis | Setiap push ke `main`/`master` | Hanya tag `v*` + `workflow_dispatch` |
| File workflow rilis | `build-apk.yml` | `release.yml` (menggantikan `build-apk.yml`) |
| Penomoran versi | Dihitung dari tag rilis terakhir via aritmetika `MAJ*100 + MIN*10 + PAT + 1` (pecah bila komponen ≥ 10; mis. `1.9.9` → `1.10.0` tidak konsisten) | Dari tag: `versionName` = tag tanpa `v`, `versionCode` = `MAJ*10000 + MIN*100 + PAT` (workflow gagal jelas bila komponen ≥ 100) |
| `versionCode` | `github.run_number` (naik per run, tidak terkait versi) | Dari tag (deterministik, bisa direproduksi dari tag yang sama) |
| Output build | Hanya APK (`LITERATE.apk`) | APK + AAB (`LITERATE-<tag>.apk`, `LITERATE-<tag>.aab`) — AAB untuk upload ke Google Play |
| Password fallback | Ada fallback password hardcoded di workflow + `build.gradle.kts` | Dihapus dari workflow; fail-fast bila secret kosong (fallback di `build.gradle.kts` dihapus lewat PR #6) |
| Keystore | Dibuat otomatis bila tidak ada | Tidak pernah dibuat otomatis; harus dari secret `RELEASE_KEYSTORE_BASE64` |
| Retensi | Hapus **semua** rilis/tag lama, hanya rilis terbaru yang tersisa | Pertahankan 5 rilis terbaru; hanya tag semver `vX.Y.Z` yang dihapus |
| Upload artifact | 30 hari | 14 hari (handoff antar job saja) |
| Pin action | Tag mayor (`@v4`) | SHA commit penuh |
| Permissions | Release CI `contents: write` di semua job | Default `contents: read`; `write` hanya untuk job `release` dan `cleanup` |
| Token | PAT (`GH_TOKEN` secret) untuk API GitHub | `GITHUB_TOKEN` bawaan |
| PR CI | Hanya `assembleDebug`, satu job | 3 job paralel: lint + unit test + build debug, concurrency cancel-in-progress, timeout per job, tanpa secret |
| Dependabot | Tidak ada | Mingguan (Senin 03:00 WIB), Gradle + GitHub Actions, maks 5 PR terbuka |

## Checklist sebelum rilis pertama dengan CI baru

- [ ] Ketiga secret sudah di-set (dan password sudah dirotasi — lihat atas).
- [ ] PR #6 sudah merge (menghapus fallback password di `build.gradle.kts`).
- [ ] PR CI hijau di `main`.
- [ ] Tag dibuat dari commit `main` yang sudah lolos PR CI.
- [ ] Setelah rilis: unduh APK dari halaman Releases, install di perangkat,
      verifikasi versi (`versionName`/`versionCode`) dan alur utama
      (login, muat konten) berjalan.
- [ ] (Disarankan) Aktifkan branch protection di `main`: wajibkan PR +
      status check PR CI hijau sebelum merge. Tanpa ini, push langsung ke
      `main` masih mungkin dan PR CI hanya berjalan setelah merge.
