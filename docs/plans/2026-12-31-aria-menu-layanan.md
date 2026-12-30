# Menu Layanan Aria Implementation Plan

> **For agentic workers:** Implement this plan task by task, using the subagent-driven-development skill (recommended) or the executing-plans skill (inline). Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pengaturan penyedia pencarian web, pembaca halaman, dan cuaca pindah dari menu Alat ke menu baru "Layanan" dengan form sederhana per penyedia (base URL + kunci API + tombol Tes); menu Alat tinggal saklar on/off dan izin per tool.

**Architecture:** Model settings baru `WebServiceSettings` (penyedia preset + base URL + kunci API + kunci Jina opsional) hidup berdampingan dengan field lama `search`/`fetch` yang dipertahankan utuh sebagai sumber migrasi dan jalur rollback. Migrasi sekali jalan di `ToolSettings.migrated()` menurunkan konfigurasi baru dari yang lama. Eksekusi search membaca model baru lewat klien per penyedia; pembaca halaman mencoba endpoint extract/contents milik penyedia search yang diset, lalu fallback Jina Reader. Cuaca tetap memakai `WeatherSettings` yang ada, hanya pindah layar dan dapat tombol Tes.

**Tech Stack:** Kotlin, Jetpack Compose Material 3, kotlinx.serialization, OkHttp (+ MockWebServer untuk test), DataStore Preferences terenkripsi yang sudah ada.

**Spec:** Desain disetujui al di chat 2026-12-31: menu baru "Layanan" berisi penyedia search + pembaca halaman + cuaca; toggle on/off tetap di menu Alat; form sederhana ala Pocket (base URL + key + tombol Tes); pembaca halaman prioritas penyedia search yang diset bila mendukung extract, fallback Jina; penyedia You.com, Exa, Tavily, Brave, SearXNG, HTML scrape; konfigurasi You.com al sekarang termigrasi otomatis.

## Global Constraints

- Branch kerja `feat/tool-mode-konteks` di atas HEAD `d024bcc`; commit lokal per task; push/merge/workflow/secret dilarang tanpa perintah eksplisit al.
- Field lama `search`, `fetch`, dan enum `SearchBackend`/`FetchBackend`/`CustomSearch` TIDAK dihapus dari model: menghapus nilai enum yang masih tersimpan membuat decode jatuh ke default seluruh ToolSettings, dan field lama adalah jalur rollback APK Fase 3/4. Yang dibuang hanya UI form kustom dan jalur eksekusi lamanya.
- Nama field kunci baru harus mengandung `apiKey` agar backup/restore `SecretFields` tetap men-strip/mengisi ulang.
- Base URL selalu terisi default penyedia dan bisa diubah; endpoint path milik preset, bukan isian pengguna.
- Kunci API tidak pernah ditulis ke log, pesan error, atau hasil Tes.
- String baru wajib ada di `values` dan `values-in`; locale lain mengikuti pola yang ada (boleh tertinggal, jangan mengarang terjemahan).
- String yatim dari form kustom dibersihkan di semua locale pada task pembersihan, bukan dibiarkan menambah daftar lintVital.
- Build uji: varian optimized, package `id.ai.aria.debug`, debug keystore persisten, `-x lintVitalOptimized` selama string yatim pra-ada belum dibersihkan terpisah.
- Setiap fase berhenti di gerbang uji HP al; tidak ada fase berikutnya atas inisiatif agen.

## Review Focus

- Konfigurasi custom lama yang tidak dikenal (bukan You.com/Exa/Tavily): jatuh ke HTML scrape, key lama tetap di field lama untuk rollback, tidak ada crash dan tidak ada peringatan UI baru.
- Kunci hanya ada di `fetch.customApiKey` (pengguna mengandalkan peminjaman key Fase 4): migrasi mengambilnya bila kunci search kosong dan origin sama.
- Extract penyedia gagal di tengah jalan (403 kunci ter-scope search saja, contents kosong, statuses error): pembaca fallback Jina, bukan error ke model.
- Base URL diubah pengguna ke host lain: kunci tetap terkirim ke host itu karena itu pilihan eksplisit pengguna, sama seperti template lama; tidak ada peminjaman kunci lintas penyedia.
- Dua layar (Alat dan Layanan) menyimpan `ToolSettings` bergantian: tidak ada yang menimpa field milik layar lain.

---

### Task 1: Model settings layanan + migrasi sekali jalan

**Files:**
- Modify: `app/src/main/java/id/ai/aria/data/settings/ToolSettings.kt`
- Test: `app/src/test/java/id/ai/aria/data/settings/WebServiceMigrationTest.kt` (baru)
- Test: `app/src/test/java/id/ai/aria/data/settings/ToolPermissionMigrationTest.kt` (pola marker yang ditiru)

**Interfaces:**
- Produces: `enum class SearchProvider { YOU, EXA, TAVILY, BRAVE, SEARXNG, HTML }`; `data class WebServiceSettings(val provider: SearchProvider = HTML, val baseUrl: String = "", val apiKey: String = "", val jinaApiKey: String = "")` dengan `val effectiveBaseUrl: String` (baseUrl terisi, atau default penyedia bila kosong) dan `val needsKey: Boolean` (YOU/EXA/TAVILY/BRAVE) dan `val supportsExtract: Boolean` (YOU/EXA/TAVILY); `SearchProvider.defaultBaseUrl: String` (YOU `https://ydc-index.io`, EXA `https://api.exa.ai`, TAVILY `https://api.tavily.com`, BRAVE `https://api.search.brave.com/res/v1`, SEARXNG dan HTML kosong); field `ToolSettings.web: WebServiceSettings` dan marker `webServiceMigrated: Boolean`.
- Consumes: field lama `search`/`fetch` apa adanya.

- [ ] **Step 1: Tulis test migrasi yang gagal**

Kasus wajib: (a) CUSTOM `https://ydc-index.io/v1/search` + key → provider YOU, apiKey sama, baseUrl kosong (default); (b) CUSTOM host `api.exa.ai` → EXA; (c) CUSTOM host `api.tavily.com` → TAVILY; (d) CUSTOM host lain (termasuk Keenable) → HTML, apiKey kosong; (e) BRAVE_API → BRAVE + `search.apiKey`; (f) SEARXNG → SEARXNG + baseUrl = `searxngUrl`; (g) HTML_SCRAPE → HTML; (h) `fetch.jinaApiKey` terbawa apa pun backend fetch-nya; (i) kunci hanya di `fetch.customApiKey` dengan origin sama dengan search custom → terambil; origin beda → tidak terambil; (j) marker sudah true → tidak migrasi ulang walau field lama berubah; (k) instalasi baru (`freshToolSettings()`) marker true, provider HTML; (l) field lama tidak berubah oleh migrasi.

- [ ] **Step 2: Jalankan test, pastikan gagal** (simbol belum ada)

Run: `./gradlew :app:testDebugUnitTest --tests "*WebServiceMigrationTest*"` (binary gradle toolchain + env seperti build Fase 4 fix1; lihat ledger `.sdd/aria-tool-mode-konteks/progress.md`)
Expected: FAIL kompilasi, `WebServiceSettings` belum ada.

- [ ] **Step 3: Implementasi model + migrasi di `ToolSettings.migrated()`**

Pengenalan penyedia custom dari host URL template (origin diekstrak pola `UnifiedWebProvider.originOf`, placeholder di authority menolak pengenalan). Migrasi hanya bila `!webServiceMigrated`, lalu marker diset true. `freshToolSettings()` menyet marker true.

- [ ] **Step 4: Jalankan test migrasi + suite settings, pastikan lolos**

- [ ] **Step 5: Commit** `feat(settings): add web service settings model and one-time migration`

### Task 2: Klien search per penyedia

**Files:**
- Modify: `app/src/main/java/id/ai/aria/tools/web/SearchBackends.kt`
- Delete: `app/src/main/java/id/ai/aria/tools/web/CustomSearchApi.kt`, `app/src/main/java/id/ai/aria/data/settings/SearchPresets.kt`
- Modify: `app/src/main/java/id/ai/aria/tools/web/WebTools.kt` (pesan error menyebut menu Layanan)
- Test: `app/src/test/java/id/ai/aria/tools/web/WebSearcherTest.kt` (baru, menggantikan `CustomSearchApiTest.kt` yang dihapus)

**Interfaces:**
- Consumes: `WebServiceSettings` dari Task 1.
- Produces: `WebSearcher.search(query, count, settings: ToolSettings)` membaca `settings.web`; request builder murni per penyedia yang bisa diuji tanpa server, pola `CustomSearchApi.request` yang lama.

Perilaku per penyedia (terverifikasi dokumentasi resmi 2026-12-31):
- YOU: `POST {base}/v1/search`, header `X-API-Key`, body `{"query":…,"count":…}`, hasil `results.web[]` field `title`/`url`, cuplikan `description` atau gabungan `snippets[]`. (Bentuk lama `results[]` sudah tidak dipakai penyedia.)
- EXA: `POST {base}/search`, header `x-api-key`, body query/numResults/type auto/contents.highlights, hasil `results[]`, cuplikan gabungan `highlights[]` atau `text`.
- TAVILY: `POST {base}/search`, header `Authorization: Bearer`, body `query`/`max_results` eksplisit/`search_depth: "basic"`, hasil `results[]` cuplikan `content`.
- BRAVE: `GET {base}/web/search?q=&count=&text_decorations=false` (+ parameter bahasa dari `SearchLanguage` yang sudah ada), header `X-Subscription-Token`, hasil `web.results[]` cuplikan `description`.
- SEARXNG: `GET {base}/search?q=&format=json&language=`, hasil `results[]` cuplikan `content`, potong ke `count` di klien. Error 403 menyebut kemungkinan `format=json` belum diaktifkan di instance.
- HTML: jalur `scrapeHtml` yang ada, tidak berubah.
- Penyedia butuh key tapi key kosong, atau SEARXNG base kosong: error jelas menyebut menu Layanan, tanpa panggilan jaringan.
- Cuplikan dipotong 600 char seperti sekarang; `distinctBy url` + `take(count)` dipertahankan.

- [ ] **Step 1: Tulis test request+parsing per penyedia yang gagal** (MockWebServer pola yang ada; periksa method, path, header auth, body; parsing fixture respons tiap penyedia; kasus key kosong; SearXNG 403)
- [ ] **Step 2: Jalankan, pastikan gagal**
- [ ] **Step 3: Implementasi; hapus `CustomSearchApi`, `SearchPresets`, `UnifiedWebProvider`**
- [ ] **Step 4: Jalankan test web + suite penuh, pastikan lolos**
- [ ] **Step 5: Commit** `feat(web): search through provider presets instead of custom templates`

### Task 3: Pembaca halaman extract penyedia → fallback Jina

**Files:**
- Modify: `app/src/main/java/id/ai/aria/tools/web/PageFetcher.kt`
- Modify: `app/src/main/java/id/ai/aria/tools/web/WebTools.kt` (pesan error)
- Test: `app/src/test/java/id/ai/aria/tools/web/PageFetcherTest.kt` (tulis ulang)

**Interfaces:**
- Consumes: `WebServiceSettings.supportsExtract`, `effectiveBaseUrl`, `apiKey`, `jinaApiKey`.
- Produces: `PageFetcher.fetch(url, settings: ToolSettings)` dengan urutan: extract penyedia (bila `supportsExtract` dan key terisi) → Jina Reader. Kegagalan extract apa pun (HTTP error, contents kosong, statuses error, failed_results) jatuh ke Jina, bukan error. Jina gagal → error menyebut kedua jalur yang dicoba tanpa membocorkan key.

Perilaku extract (terverifikasi dokumentasi resmi 2026-12-31):
- YOU: `POST {base}/v1/extract`, header `X-API-Key`, body `{"url":…}`; teks dari `contents.full_page.markdown`; kosong = gagal → Jina. (Kunci bisa ter-scope search saja dan 403 di sini; itu kasus fallback utama.)
- EXA: `POST {base}/contents`, header `x-api-key`, body `{"urls":[url],"text":true}`; periksa `statuses[]`, teks `results[0].text`.
- TAVILY: `POST {base}/extract`, Bearer, body `{"urls":[url],"format":"markdown"}`; teks `results[0].raw_content`; URL di `failed_results` = gagal → Jina.
- Jina: `GET https://r.jina.ai/{url}`, `Authorization: Bearer` hanya bila `jinaApiKey` terisi; `pageOf` yang ada dipertahankan.
- Jalur DIRECT dan CUSTOM lama dihapus dari eksekusi.

- [ ] **Step 1: Tulis test yang gagal**: extract sukses per penyedia (3), extract 403 → Jina, contents kosong → Jina, statuses error → Jina, penyedia tanpa extract (BRAVE) langsung Jina, Jina tanpa key tanpa header auth, Jina dengan key Bearer, dua-duanya gagal → error.
- [ ] **Step 2: Jalankan, pastikan gagal**
- [ ] **Step 3: Implementasi**
- [ ] **Step 4: Jalankan test web + suite penuh, pastikan lolos**
- [ ] **Step 5: Commit** `feat(web): read pages via provider extract with Jina fallback`

### Task 4: Fungsi Tes layanan (search + cuaca)

**Files:**
- Create: `app/src/main/java/id/ai/aria/tools/web/ServiceProbe.kt`
- Modify: `app/src/main/java/id/ai/aria/tools/weather/WeatherTool.kt` (ekstrak geocode+forecast agar bisa dipanggil probe tanpa mengubah perilaku tool)
- Test: `app/src/test/java/id/ai/aria/tools/web/ServiceProbeTest.kt` (baru)

**Interfaces:**
- Produces: `suspend fun probeSearch(web: WebServiceSettings): ProbeResult` dan `suspend fun probeWeather(weather: WeatherSettings): ProbeResult`, dengan `sealed interface ProbeResult { data class Ok(val summary: String); data class Failed(val message: String) }`. Probe memakai draft belum tersimpan, satu panggilan contoh (search query tetap, count 3; cuaca geocoding kota contoh + forecast), ringkasan Ok menyebut jumlah hasil + judul pertama (search) atau nama tempat + suhu (cuaca). Pesan gagal tidak mengandung key.

- [ ] **Step 1: Tulis test probe yang gagal** (MockWebServer: Ok, HTTP 401, key kosong tanpa panggilan jaringan, cuaca Ok, geocoding tanpa hasil)
- [ ] **Step 2: Jalankan, pastikan gagal**
- [ ] **Step 3: Implementasi di atas `WebSearcher`/jalur cuaca yang ada**
- [ ] **Step 4: Jalankan test + suite penuh, pastikan lolos**
- [ ] **Step 5: Commit** `feat(web): add service probe for search and weather`

### Task 5: Menu Layanan + menu Alat tinggal saklar

**Files:**
- Create: `app/src/main/java/id/ai/aria/feature/settings/ServiceSettingsScreen.kt`
- Modify: `app/src/main/java/id/ai/aria/feature/settings/SettingsPage.kt` (halaman `SERVICES` di section CAPABILITIES, sesudah TOOLS)
- Modify: `app/src/main/java/id/ai/aria/feature/settings/SettingsScreen.kt` (destinasi + ringkasan baris: nama penyedia search aktif)
- Modify: `app/src/main/java/id/ai/aria/ui/navigation/Routes.kt`, `app/src/main/java/id/ai/aria/ui/navigation/AppNavHost.kt`
- Modify: `app/src/main/java/id/ai/aria/feature/settings/SettingsItems.kt` (indeks pencarian: layanan, pencarian web, pembaca halaman, cuaca)
- Modify: `app/src/main/java/id/ai/aria/feature/settings/ToolSettingsScreen.kt` (extras web dihapus; `canSave` tidak lagi digerbang kelengkapan search/fetch; draft melindungi `web`+`weather` dari timpa)
- Delete: `app/src/main/java/id/ai/aria/feature/settings/WebServiceCards.kt` (kartu dipindah/dirombak ke layar baru)
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-in/strings.xml`

**Interfaces:**
- Consumes: model Task 1, probe Task 4, komponen `TestCard`/`SecretField`/`FormField`/`ChoicePill`/`SaveAction` yang ada.
- Produces: layar Layanan pola draft/saved/SaveAction yang sama dengan `NetworkSettingsScreen`; simpan melindungi field milik layar lain (`draft.copy(permissions = persisted.permissions, access = persisted.access, phoneUse = persisted.phoneUse, mcpServers = persisted.mcpServers, memory = persisted.memory)` — hanya `web` dan `weather` yang ditulis layar ini).

Isi layar, urutan dari atas:
1. **Pencarian web**: pilihan penyedia (You.com/Exa/Tavily/Brave/SearXNG/Tanpa key), field Base URL (placeholder default penyedia; disembunyikan untuk HTML), field Kunci API (disembunyikan untuk SearXNG/HTML), tombol Tes + status hasil. Ganti penyedia mengosongkan baseUrl (kembali ke default penyedia baru) dan mempertahankan key hanya bila penyedia sama-sama butuh key? Tidak: key dikosongkan saat ganti penyedia, agar key satu penyedia tidak terkirim ke penyedia lain.
2. **Pembaca halaman**: teks penjelasan prioritas extract penyedia → Jina, field Kunci Jina (opsional). Tanpa pilihan backend.
3. **Cuaca**: field base URL prakiraan + pencarian kota, tombol Tes + status.
- `canSave`: penyedia butuh key → key terisi; SEARXNG → base terisi; selain itu selalu bisa simpan. Tombol Tes aktif mengikuti syarat yang sama untuk kartunya.
- Menu Alat: kategori WEB tetap berisi saklar `web_search`/`read_webpage`/`get_weather`, tanpa form.

- [ ] **Step 1: Implementasi layar + navigasi + indeks pencarian** (tidak ada test UI web yang ada; verifikasi lewat build + uji HP)
- [ ] **Step 2: Rombak `ToolSettingsScreen` dan hapus `WebServiceCards.kt`**
- [ ] **Step 3: String baru values + values-in; build debug kompilasi bersih**
- [ ] **Step 4: Suite penuh lolos**
- [ ] **Step 5: Commit** `feat(settings): move web and weather services to their own menu`

### Task 6: Pembersihan string yatim + build uji

**Files:**
- Modify: semua `app/src/main/res/values*/strings.xml` (hapus 19–21 string form kustom per locale: `tools_search_backend_custom`, `tools_search_custom_*`, `tools_search_method_*`, `tools_fetch_backend_custom*`, `tools_fetch_custom_url*`, `tools_fetch_backend_direct*`)
- Test: suite penuh + build optimized

- [ ] **Step 1: Hapus string yatim di semua locale; grep memastikan tidak ada referensi tersisa**
- [ ] **Step 2: Suite unit test penuh lolos**
- [ ] **Step 3: Build optimized `aria-layanan-optimized.apk`** (package/versionCode/sertifikat debug tetap sama, install menimpa; APK Fase 4 fix1 tidak ditimpa)
- [ ] **Step 4: Commit** `chore(settings): drop orphaned custom web form strings`
- [ ] **Step 5: Serahkan APK + checklist uji HP**: konfigurasi You.com lama termigrasi (penyedia You.com, key terisi, Tes search hijau), search + baca halaman jalan, menu Alat tinggal saklar, ganti penyedia mengosongkan key, cuaca Tes hijau.

## Di luar cakupan

- Penyedia di luar daftar (termasuk Keenable) dan form template kustom: dibuang sesuai desain; konfigurasi custom tak dikenal jatuh ke HTML scrape.
- Menghapus field/model lama `search`/`fetch`: ditunda demi rollback; pembersihan model adalah pekerjaan terpisah setelah menu Layanan terbukti di HP.
- Sisa checklist Fase 4 (ambang 64k batas ronde, ambang Mati, budget 1/0): tetap diuji pada build yang sama atau berikutnya, tidak tercampur task ini.
- Pembersihan 56 string preset yatim pra-ada: tetap pekerjaan terpisah sebelum release.
