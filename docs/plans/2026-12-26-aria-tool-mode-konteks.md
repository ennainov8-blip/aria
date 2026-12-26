# Aria: Tool Bertahap, Mode Daily/Coding, dan Konteks — Implementation Plan

> **For agentic workers:** Implement this plan task by task, using the subagent-driven-development skill (recommended) or the executing-plans skill (inline). Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Aria hanya menampilkan 15 core tool ke model (sisanya deferred lewat `search_tools`), mode disederhanakan jadi Daily/Coding per chat/agent, auto-compact memakai ambang token dengan model bantu, dan `run_command`/backend web disatukan — tanpa mengubah perilaku yang tidak disebut desain.

**Architecture:** `ToolRegistry` (sudah ada) diberi metadata tier core/deferred dan state tool-terbuka per chat; `ConversationRunner` meminta specs yang terlihat saja dan menyisipkan katalog deferred satu baris per tool ke system prompt. Mode adalah profil (`ChatMode` + nilai default per mode) yang disimpan di `ChatEntity`/`AgentProfile` dan diterapkan sebagai lapisan di atas `ToolSettings` yang sudah ada, bukan menggantikannya. Compaction tetap di `ConversationRunner.summarize`/`ContextCompaction`, hanya pemicu, pilihan model, dan fallback-nya yang berubah.

**Tech Stack:** Kotlin, Android (Room v12 dengan AutoMigration, kotlinx.serialization untuk settings), Gradle wrapper repo (`./gradlew`), unit test JVM di `app/src/test`.

**Spec:** Desain terkunci dari diskusi al–Muse 2026-12-26 (tidak ada file spec terpisah; nilai persisnya disalin ke Global Constraints di bawah dan itulah sumber kebenarannya).

**Base branch:** Eksekusi di branch baru yang dibuat dari `origin/feat/context-diet` (commit saat rencana ditulis: `343ca20`), BUKAN dari `main`. Branch itu sudah memuat diet konteks (`conversation/ContextDiet.kt`), auto-compact 85% (`conversation/ContextCompaction.kt`, `AUTO_COMPACT_AT = 0.85`), dan batas hasil tool 12k (`tools/ToolOutputOverflow.kt`, `DEFAULT_MAX_CHARS = 12_000`). Jangan merge `feat/context-diet` ke `main` sebagai bagian dari rencana ini.

## Global Constraints

- 15 core tool persis: `search_tools`, `ask_user`, `use_skill`, `memory_search`, `memory_save`, `todo_write`, `web_search`, `read_webpage`, `run_command`, `read_path`, `write_file`, `edit_file`, `send_files`, `phone_screen`, `phone_action`. Tidak lebih, tidak kurang.
- `list_files` + `read_file` digabung menjadi `read_path`: folder menghasilkan daftar isi, file teks menghasilkan isi, gambar ditampilkan sebagai attachment. Mendukung `start_line`/`end_line`. Jendela baca default 16.000 karakter, mode Coding sampai 32.000 karakter. Batas file fisik tetap 4 MB (`MAX_TEXT_BYTES = 4L * 1024 * 1024` yang sudah ada di `FileTools.kt`).
- `write_file`/`edit_file`, `web_search`/`read_webpage`, dan `phone_screen`/`phone_action` tetap tool terpisah.
- Semua tool lain deferred, termasuk semua tool MCP (dari `McpToolbox` lewat `ToolSource`) dan `run_python`. Tool deferred tidak tampil sebagai spec sampai dibuka lewat `search_tools`; setelah dibuka tetap aktif selama chat itu (bukan global, bukan per run).
- `search_tools` mencari berdasarkan kata/frasa; penilaian kecocokan memakai nama, tag, deskripsi, dan frasa utuh. System prompt memuat katalog ringkas satu baris per tool deferred (nama + kegunaan singkat), bukan skemanya.
- `memory_update` dan `memory_delete` deferred, tetapi otomatis terbuka setelah `memory_search` atau `memory_save` dipanggil di chat itu.
- Mode hanya dua: Daily dan Coding, dipilih per chat/agent, menggantikan preset `EVERYDAY`/`BOTH`/`DEVELOPER` (`ModePreset` di `data/settings/ModeSettings.kt`).
- Daily: asisten harian (chat, kontrol HP, web, memori, reminder, alarm, file ringan); shell/MCP/multi-agent tersembunyi secara default; environment default sandbox/Shizuku.
- Coding: Linux environment default (Shizuku tetap bisa dipilih, mis. untuk install/uji APK); file/Git/test/build; dokumentasi web; skill coding; folder proyek; prompt khusus coding; auto-compact 128k; batas hasil tool 24.000 karakter; `read_path` sampai 32.000 karakter.
- Saklar lanjutan phone control, shell, MCP, dan multi-agent tetap tersedia di kedua mode (field yang sudah ada di `ModeSettings`: `phoneControl`, `shellAndFiles`, `mcp`, `multipleAgents`).
- Auto-compact: opsi ambang mati/64k/128k/256k/512k token, dengan pengaman 85% context window (mana yang tercapai lebih dulu). Menggantikan pemicu Boolean `ChatSettings.autoCompact` + 85% saja yang sekarang.
- Budget run dapat diatur manual; default tanpa batas. Tidak ada batas langkah/token bawaan baru.
- Model bantu murah terpisah untuk compaction dan judul chat (`ChatTitler`).
- Fallback compaction berurutan: model bantu → model utama sekali, hanya bila kegagalannya spesifik pada model bantu → deterministic sebagai fallback terakhir.
- Satu `run_command` dengan parameter `environment`: `sandbox`/`linux`/`termux`/`shizuku`/`root` (memetakan ke `ShellMode` yang sudah ada di `ToolSettings.kt`). Kosong berarti environment default. Hanya environment yang siap dan diizinkan yang ditampilkan ke model. Izin dapat berbeda per environment. Sesi Linux persisten per chat (`system/shell/LinuxSessions.kt`) tidak terganggu saat environment lain dipakai.
- `web_search` dan `read_webpage` tetap dua tool; backend disatukan hanya bila penyedia yang dipilih mendukung search+extract sekaligus. Backend yang sekarang (`SearchBackend`: `HTML_SCRAPE`/`SEARXNG`/`BRAVE_API`/`CUSTOM`; `FetchBackend`: `DIRECT`/`JINA_READER`/`CUSTOM`) tidak dihapus.
- Urutan fase tetap: (1) fondasi tool registry core/deferred + `search_tools` + `read_path`, (2) mode Daily/Coding, (3) auto-compact ambang + model bantu + budget run, (4) `run_command` multi-environment + backend web.
- Setiap fase berhenti di build debug yang diuji al di HP sebelum fase berikutnya dimulai. Fase berikutnya tidak dimulai atas inisiatif agen.
- Commit, push, merge, dan menjalankan workflow GitHub Actions hanya atas perintah eksplisit al. Langkah "Commit" di task-task bawah adalah langkah eksekusi nanti yang menunggu perintah itu, bukan izin yang sudah diberikan.
- Test dijalankan dengan `./gradlew :app:testDebugUnitTest` (saring per kelas dengan `--tests "<fqcn>"`). Di JVM test, paksa IPv4 bila test jaringan lokal gagal seperti baseline sebelumnya; catat bila itu terjadi.

## Review Focus

1. Model memanggil tool deferred yang belum dibuka (menebak nama dari katalog) — panggilan harus ditolak dengan pesan yang mengarahkan ke `search_tools`, bukan dieksekusi diam-diam dan bukan error generik "does not exist". Test di Task 4.
2. `search_tools` dengan query kosong, hanya kata umum ("tool", "the"), atau frasa yang tidak cocok dengan apa pun — harus mengembalikan hasil kosong yang jelas tanpa membuka tool apa pun, dan tanpa membuka semua tool sebagai fallback. Test di Task 2.
3. `read_path` pada file biner, file teks di atas 4 MB, dan rentang `start_line` > `end_line` atau di luar jumlah baris — harus error yang bisa ditindaklanjuti model (bukan crash, bukan isi sampah biner, bukan jendela kosong tanpa penjelasan). Test di Task 3.
4. Pengguna lama dengan preset `DEVELOPER`/`EVERYDAY` dan chat/agent yang sudah ada sebelum mode Daily/Coding — migrasi tidak boleh mematikan phone control/shell yang sebelumnya menyala, dan chat lama harus mendapat mode yang masuk akal tanpa kehilangan riwayat. Test di Task 5 dan Task 6.
5. Compaction saat model bantu gagal (kegagalan spesifik model bantu vs kegagalan umum seperti jaringan putus) dan budget run habis di tengah rangkaian tool call — fallback hanya naik satu tingkat sesuai aturan, dan run berhenti rapi dengan hasil parsial tersimpan, bukan loop atau chat rusak. Test di Task 9 dan Task 10.

---

## Peta File

Kode nyata di `origin/feat/context-diet` yang menjadi pijakan rencana ini:

- `app/src/main/java/id/ai/aria/tools/Tool.kt` — interface `Tool` (`spec: ToolSpec`, `defaultPermission`, `promptNote(settings)`, `execute(arguments, settings, context)`), `ToolContext(chatId, commands, callId)`, `ToolOutcome`.
- `app/src/main/java/id/ai/aria/tools/ToolRegistry.kt` — `ToolRegistry(builtIn, sources, overflow)`; `specs(settings)`, `promptNotes(settings)`, `run(call, settings, context)`, `find(name)`, `permission(...)`. Saat ini `specs()` menampilkan semua tool yang permission-nya bukan `OFF`.
- `app/src/main/java/id/ai/aria/AppContainer.kt` — daftar 35 tool built-in disusun di `val tools = ToolRegistry(listOf(...), sources = listOf(mcp), overflow = ToolOutputOverflow(...))`, termasuk `ListFilesTool`, `ReadFileTool`, `RunPythonTool`, dan `mcp` (`McpToolbox`) sebagai `ToolSource`.
- `app/src/main/java/id/ai/aria/conversation/ConversationRunner.kt` — `toolSpecsFor(info, toolSettings)` memanggil `tools.specs(toolSettings)`; `buildTurns(...)` menyisipkan `tools.promptNotes(toolSettings)` ke system prompt; `maybeAutoCompact(chatId)` dan `summarize(chatId)` menangani compaction; `ChatTitler` dibuat di sini.
- `app/src/main/java/id/ai/aria/tools/files/FileTools.kt` — `ListFilesTool` (`list_files`, `MAX_ENTRIES = 200`), `ReadFileTool` (`read_file`, `MAX_TEXT_CHARS = 16_000`, `MAX_TEXT_BYTES = 4 MB`, parameter `offset`), `WriteFileTool` (`write_file`).
- `app/src/main/java/id/ai/aria/data/settings/ModeSettings.kt` — `ModePreset { EVERYDAY, BOTH, DEVELOPER }` dan `ModeSettings(onboarded, phoneControl, shellAndFiles, mcp, multipleAgents)`; `feature/mode/ModeTools.kt` memetakan saklar ke permission tool (`PHONE_CONTROL_TOOLS`, `SHELL_AND_FILES_TOOLS`); UI di `feature/mode/ModeScreen.kt`.
- `app/src/main/java/id/ai/aria/data/settings/ChatSettings.kt` — `autoCompact: Boolean`, `compactSuggestAt`, `contextWindows`; UI di `feature/settings/ChatSettingsScreen.kt`.
- `app/src/main/java/id/ai/aria/conversation/ContextCompaction.kt` — `shouldAutoCompact(used, limit, enabled)` dengan `AUTO_COMPACT_AT = 0.85`; test di `app/src/test/java/id/ai/aria/conversation/ContextCompactionTest.kt`.
- `app/src/main/java/id/ai/aria/data/db/Entities.kt` — `ChatEntity` (punya `agentId`, belum punya mode); `data/db/AppDatabase.kt` Room version 12 dengan AutoMigration berurutan 1→12.
- `app/src/main/java/id/ai/aria/data/settings/AgentSettings.kt` — `AgentProfile` (punya `toolPermissions`, `systemPromptTemplate`); `data/settings/SettingsModels.kt` — `ModelSelection(providerId, modelId, reasoningEffort)`.
- `app/src/main/java/id/ai/aria/tools/system/RunCommandTool.kt` — `run_command` saat ini memakai `ShellAccess` dan `AccessSettings.shell` (`ShellMode { SANDBOX, LINUX, TERMUX, SHIZUKU, ROOT }` di `ToolSettings.kt`); `system/shell/ShellAccess.kt` menyediakan `shell(mode)` dan `status(mode, probeRoot)` per mode.
- `app/src/main/java/id/ai/aria/tools/web/WebTools.kt` — `WebSearchTool(WebSearcher)`, `ReadWebpageTool(PageFetcher)`; backend di `tools/web/SearchBackends.kt` (`WebSearcher.search(query, count, settings)`) dan `tools/web/PageFetcher.kt` (`fetch(url, settings)`).

File baru yang dibuat rencana ini: `tools/ToolTier.kt`, `tools/SearchToolsTool.kt`, `tools/files/ReadPathTool.kt` (atau di dalam `FileTools.kt` mengikuti pola yang ada — pilih satu dan konsisten), `data/settings/ChatMode.kt`, beserta test pasangannya di `app/src/test/java/id/ai/aria/...` mengikuti struktur paket yang sama.

---

## Fase 1 — Fondasi tool: registry core/deferred, `search_tools`, `read_path`

Hasil fase: model hanya melihat 15 core tool + katalog deferred; tool deferred bisa dibuka lewat `search_tools` dan tetap aktif selama chat; `read_path` menggantikan `list_files`/`read_file`. Berhenti di build debug untuk diuji al.

### Task 1: Metadata tier core/deferred di registry

**Files:**
- Create: `app/src/main/java/id/ai/aria/tools/ToolTier.kt`
- Modify: `app/src/main/java/id/ai/aria/tools/Tool.kt` (tambah properti tier + tag pada interface `Tool`)
- Modify: `app/src/main/java/id/ai/aria/tools/ToolRegistry.kt` (`specs`/`promptNotes` menerima set tool terbuka)
- Test: `app/src/test/java/id/ai/aria/tools/ToolRegistryTierTest.kt` (baru)

**Interfaces:**
- Consumes: `Tool.spec.name`, `ToolSettings.permission(name, default)`, `ToolPermission { OFF, ASK, AUTO }` yang sudah ada.
- Produces:
  - `enum class ToolTier { CORE, DEFERRED }`
  - `Tool.tier: ToolTier` (default `DEFERRED`, di-override core tool) dan `Tool.tags: Set<String>` (default kosong).
  - `ToolRegistry.CORE_TOOL_NAMES: Set<String>` berisi persis 15 nama core dari Global Constraints (tanpa `search_tools`/`read_path` yang belum ada — keduanya ditambahkan di Task 2/3, jadi sampai Task 3 selesai set ini berisi 13 nama yang sudah ada; test Task 3 yang mengunci angka 15).
  - `fun ToolRegistry.specs(settings: ToolSettings, opened: Set<String>): List<ToolSpec>` — hanya core + `opened`, tetap menyaring permission `OFF`.
  - `fun ToolRegistry.deferredCatalog(settings: ToolSettings, opened: Set<String>): List<ToolCatalogEntry>` dengan `data class ToolCatalogEntry(val name: String, val summary: String)` — satu baris per tool deferred yang belum terbuka dan permission-nya bukan `OFF`; `summary` diambil dari kalimat pertama deskripsi spec, dipotong maksimal 120 karakter.
  - `specs(settings)` lama dipertahankan sebagai delegasi `specs(settings, opened = all deferred names)` agar pemanggil lain tidak pecah sebelum Task 4.

- [x] **Step 1: Tulis test gagal** — registry berisi tool core `ask_user`, deferred `set_alarm`, dan deferred ber-permission `OFF`: `specs(settings, opened = emptySet())` hanya berisi `ask_user`; dengan `opened = setOf("set_alarm")` berisi keduanya; `deferredCatalog` berisi `set_alarm` saat belum terbuka, kosong setelah terbuka, dan tidak pernah berisi tool `OFF`.
- [x] **Step 2: Jalankan test, pastikan gagal** — `./gradlew :app:testDebugUnitTest --tests "id.ai.aria.tools.ToolRegistryTierTest"`, Expected: FAIL (simbol `ToolTier`/`opened` belum ada).
- [x] **Step 3: Implementasikan** `ToolTier`, properti `tier`/`tags` di `Tool`, dan dua fungsi registry di atas. Tandai `tier = CORE` pada tool yang sudah ada: `AskUserTool`, `UseSkillTool`, `MemorySearchTool`, `MemorySaveTool`, `TodoWriteTool`, `WebSearchTool`, `ReadWebpageTool`, `RunCommandTool`, `WriteFileTool`, `EditFileTool`, `SendFilesTool`, `PhoneScreenTool`, `PhoneActionTool`. Semua tool lain (termasuk dari `ToolSource`/MCP, yang tidak bisa di-override) otomatis `DEFERRED` lewat default interface.
- [x] **Step 4: Jalankan test, pastikan lolos**, lalu `./gradlew :app:testDebugUnitTest` penuh untuk memastikan tidak ada regresi registry.
- [x] **Step 5: Commit** (hanya atas perintah eksplisit al): `git add` file task ini, pesan `feat(tools): add core/deferred tiers to ToolRegistry`.

### Task 2: `search_tools` dengan penilaian kata/frasa

**Files:**
- Create: `app/src/main/java/id/ai/aria/tools/SearchToolsTool.kt`
- Modify: `app/src/main/java/id/ai/aria/tools/ToolRegistry.kt` (fungsi pencarian)
- Modify: `app/src/main/java/id/ai/aria/AppContainer.kt` (daftarkan `SearchToolsTool` di daftar built-in)
- Test: `app/src/test/java/id/ai/aria/tools/SearchToolsTest.kt` (baru)

**Interfaces:**
- Consumes: `ToolRegistry.deferredCatalog(...)` dan daftar tool dari Task 1; `ToolContext.chatId`.
- Produces:
  - `fun ToolRegistry.searchDeferred(query: String, settings: ToolSettings, opened: Set<String>): List<String>` — nama tool deferred yang cocok, terurut skor tertinggi dulu, maksimal 8.
  - `SearchToolsTool` dengan `NAME = "search_tools"`, `tier = CORE`, parameter `query: String` (wajib). Hasil eksekusi berupa teks yang menyebut tool yang dibuka; pembukaan dicatat lewat callback `onOpened: (chatId: String, names: Set<String>) -> Unit` yang disuntikkan dari `AppContainer` (state per chat-nya sendiri dibuat di Task 4; di task ini callback boleh berupa lambda yang diteruskan `ConversationRunner` — bila wiring itu belum ada, verifikasi di kode siapa pemilik state per chat yang paling masuk akal dan catat pilihannya di commit message).
  - Aturan skor persis: frasa utuh query muncul di nama/deskripsi = 100; kata query sama persis dengan token nama tool (dipisah `_`) = 40 per kata; kata query ada di `tags` = 30 per kata; kata query muncul sebagai substring deskripsi = 10 per kata. Hanya skor > 0 yang dikembalikan. Query kosong/setelah dibuang kata umum (`tool`, `tools`, `the`, `a`, `please`) menjadi kosong → hasil kosong, tidak membuka apa pun.

- [x] **Step 1: Tulis test gagal** — mencakup Review Focus #2: query `"alarm"` membuka `set_alarm`; query `"set alarm"` menempatkan `set_alarm` di atas `set_timer`; query `""`, `"tool"`, dan `"xyzzy tidak ada"` mengembalikan kosong; tool ber-permission `OFF` tidak pernah muncul; tool yang sudah terbuka tidak dikembalikan lagi.
- [x] **Step 2: Jalankan test, pastikan gagal** — `./gradlew :app:testDebugUnitTest --tests "id.ai.aria.tools.SearchToolsTest"`, Expected: FAIL.
- [x] **Step 3: Implementasikan** `searchDeferred` sesuai aturan skor di atas dan `SearchToolsTool` (deskripsi spec menjelaskan: cari tool tambahan berdasarkan kata/frasa, tool yang ditemukan langsung bisa dipakai di chat ini). Beri `tags` secukupnya pada tool deferred yang namanya tidak menjelaskan dirinya (minimal: reminder/alarm/timer, `run_python`, `phone_screenshot`, `phone_handoff`, tool chat, tool show_*).
- [x] **Step 4: Jalankan test, pastikan lolos.**
- [x] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(tools): add search_tools for deferred tools`.

### Task 3: `read_path` menggantikan `list_files` + `read_file`

**Files:**
- Create: `app/src/main/java/id/ai/aria/tools/files/ReadPathTool.kt`
- Modify: `app/src/main/java/id/ai/aria/tools/files/FileTools.kt` (hapus `ListFilesTool` dan `ReadFileTool` setelah `read_path` jalan; `WriteFileTool` tetap)
- Modify: `app/src/main/java/id/ai/aria/AppContainer.kt` (ganti dua tool lama dengan `ReadPathTool(deviceFiles, attachments)`)
- Modify: `app/src/main/java/id/ai/aria/tools/ToolRegistry.kt` (`CORE_TOOL_NAMES` menjadi persis 15)
- Test: `app/src/test/java/id/ai/aria/tools/files/ReadPathToolTest.kt` (baru)

**Interfaces:**
- Consumes: `DeviceFiles` dan `AttachmentStore` yang sama seperti `ReadFileTool` sekarang; batas yang sudah ada `MAX_ENTRIES = 200`, `MAX_TEXT_BYTES = 4 MB`, `MAX_IMAGE_BYTES = 32 MB`.
- Produces: `ReadPathTool` dengan `NAME = "read_path"`, `tier = CORE`, parameter: `path: String` (wajib), `start_line: Int?`, `end_line: Int?`, `max_chars: Int?` (dibatasi pemanggil mode; default jendela 16.000). Perilaku persis:
  - Path folder → daftar isi seperti `list_files` sekarang (maksimal 200 entri + catatan sisa).
  - Path file teks → isi dengan nomor baris, dibatasi jendela karakter (default 16.000; nilai dari `max_chars` di-clamp ke 1.000..32.000); bila terpotong, hasil menyebut rentang baris yang ditampilkan dan cara melanjutkan (`start_line` berikutnya).
  - `start_line`/`end_line` 1-based inklusif; `start_line > end_line` atau `start_line` melebihi jumlah baris → `ToolOutcome.error` yang menyebut jumlah baris file.
  - Path gambar → attachment seperti `read_file` sekarang.
  - File di atas 4 MB atau terdeteksi biner (byte NUL pada 8 KB pertama) → error yang menyebut ukuran/jenis dan menyarankan `run_command` untuk memeriksa sebagian.

- [ ] **Step 1: Tulis test gagal** — folder, file teks utuh, file teks terpotong jendela, rentang baris valid, dan Review Focus #3: file biner, file > 4 MB, `start_line > end_line`, `start_line` di luar rentang. Pakai fake/temp dir mengikuti pola test file yang sudah ada (`app/src/test/java/id/ai/aria/data/files/FileLibraryTest.kt` sebagai rujukan pola).
- [ ] **Step 2: Jalankan test, pastikan gagal** — `./gradlew :app:testDebugUnitTest --tests "id.ai.aria.tools.files.ReadPathToolTest"`, Expected: FAIL.
- [ ] **Step 3: Implementasikan** `ReadPathTool` dengan memakai ulang jalur `DeviceFiles.withLocalCopy` yang dipakai `ReadFileTool`; hapus `ListFilesTool`/`ReadFileTool` dan semua referensinya (cari `list_files`/`read_file` di seluruh `app/src/main`, termasuk `ui/components/ToolCatalog.kt` dan string resource yang menyebut nama tool — nama di UI mengikuti `read_path`, teks bantuan diperbarui, terjemahan bahasa lain boleh menyusul dan dicatat di laporan fase).
- [ ] **Step 4: Jalankan test task ini + test penuh**, pastikan lolos; tambahkan assert di `ToolRegistryTierTest` bahwa `CORE_TOOL_NAMES` persis 15 nama Global Constraints.
- [ ] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(tools): merge list_files/read_file into read_path`.

### Task 4: Wiring per chat — katalog di system prompt, state tool terbuka, penolakan tool belum dibuka

**Files:**
- Modify: `app/src/main/java/id/ai/aria/conversation/ConversationRunner.kt` (`toolSpecsFor`, `buildTurns`, jalur eksekusi tool)
- Modify: `app/src/main/java/id/ai/aria/tools/ToolRegistry.kt` (`run(...)` menerima `opened`)
- Test: `app/src/test/java/id/ai/aria/conversation/DeferredToolsWiringTest.kt` (baru; bila `ConversationRunner` terlalu berat untuk unit test, ekstrak logika murninya ke `conversation/DeferredToolState.kt` dan test di sana — keputusan dicatat di laporan fase)

**Interfaces:**
- Consumes: `specs(settings, opened)`, `deferredCatalog(settings, opened)`, `searchDeferred(...)` dari Task 1–2.
- Produces:
  - State tool terbuka per chat: `class OpenedTools` dengan `fun opened(chatId: String): Set<String>` dan `fun open(chatId: String, names: Set<String>)`, hidup selama proses aplikasi (tidak persisten antar restart — chat lama yang dibuka lagi mulai dari core saja; ini konsekuensi yang diterima desain "tetap aktif selama chat itu" dalam satu sesi aplikasi, dan harus disebut di laporan fase ke al).
  - System prompt memuat blok katalog: baris pembuka yang menjelaskan tool tambahan dibuka lewat `search_tools`, lalu satu baris `- nama: ringkasan` per entri `deferredCatalog`. Blok tidak muncul bila katalog kosong.
  - Eksekusi tool deferred yang belum terbuka → `ToolOutcome.error` berbunyi persis pola: `Tool "<nama>" is not loaded in this chat yet. Call search_tools with related keywords to load it, then retry.` (Review Focus #1).
  - Setelah `memory_search` atau `memory_save` berhasil dieksekusi, `memory_update` dan `memory_delete` otomatis masuk `opened` chat itu.

- [ ] **Step 1: Tulis test gagal** — specs awal chat hanya core; setelah `search_tools("alarm")` specs memuat `set_alarm` dan tetap memuatnya pada run berikutnya di chat yang sama tetapi tidak di chat lain; panggilan langsung `set_alarm` sebelum dibuka ditolak dengan pesan di atas; setelah `memory_search`, `memory_update`/`memory_delete` terlihat; blok katalog muncul satu baris per tool deferred dan hilang untuk tool yang sudah terbuka.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** wiring-nya; pastikan jalur compaction (`summarize`) dan prompt preview memakai specs yang sama agar tidak ada jalur yang diam-diam menampilkan semua tool.
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Gerbang fase 1** — build debug (`./gradlew :app:assembleDebug`), serahkan APK ke al untuk diuji di HP: chat biasa, minta alarm (harus lewat `search_tools`), baca folder dan file lewat `read_path`, simpan lalu ubah memori. **Berhenti. Fase 2 hanya dimulai atas perintah al.**
- [ ] **Step 6: Commit** (hanya atas perintah eksplisit al): pesan `feat(tools): deferred tools per chat with catalog prompt`.

---

## Fase 2 — Mode Daily dan Coding per chat/agent

Hasil fase: preset lama hilang, setiap chat/agent punya mode Daily atau Coding dengan default sesuai desain, saklar lanjutan tetap bekerja. Berhenti di build debug untuk diuji al.

### Task 5: `ChatMode` dan profil default per mode + migrasi preset lama

**Files:**
- Create: `app/src/main/java/id/ai/aria/data/settings/ChatMode.kt`
- Modify: `app/src/main/java/id/ai/aria/data/settings/ModeSettings.kt` (hapus `ModePreset`, tambah migrasi)
- Modify: `app/src/main/java/id/ai/aria/feature/mode/ModeScreen.kt`, `feature/onboarding/OnboardingStep.kt`, `feature/onboarding/Survey.kt`, `feature/onboarding/pages/SurveyPages.kt` (semua pemakai `ModePreset` — verifikasi daftar lengkap dengan `git grep ModePreset` saat eksekusi)
- Test: `app/src/test/java/id/ai/aria/data/settings/ChatModeTest.kt` (baru), perbarui `app/src/test/java/id/ai/aria/data/settings/ModeSettingsTest.kt` dan `app/src/test/java/id/ai/aria/feature/mode/ModeToolsTest.kt`

**Interfaces:**
- Consumes: `ModeSettings` dan saklar yang sudah ada; `ShellMode`.
- Produces:
  - `@Serializable enum class ChatMode { DAILY, CODING }`
  - `data class ModeProfile(val defaultShell: ShellMode, val toolResultMaxChars: Int, val readPathMaxChars: Int, val autoCompactThreshold: Int?, val codingPrompt: Boolean)` dengan nilai persis: Daily = shell `SANDBOX` (Shizuku dipilih lewat saklar/izin yang sudah ada), hasil tool 12.000, `read_path` 16.000, ambang auto-compact mengikuti pengaturan global Fase 3 (di fase ini `null` = perilaku 85% sekarang), `codingPrompt = false`. Coding = shell `LINUX`, hasil tool 24.000, `read_path` 32.000, ambang 128.000, `codingPrompt = true`.
  - `fun ChatMode.profile(): ModeProfile`
  - Migrasi preset lama (Review Focus #4): `DEVELOPER` → mode default agent `CODING`; `EVERYDAY` dan `BOTH` → `DAILY`; kombinasi saklar manual (`preset == null`) → `DAILY` dengan saklar dipertahankan apa adanya. Saklar `phoneControl`/`shellAndFiles`/`mcp`/`multipleAgents` tidak diubah nilainya oleh migrasi.

- [ ] **Step 1: Tulis test gagal** — nilai profil kedua mode persis seperti di atas; migrasi ketiga preset dan kombinasi manual; saklar tidak berubah setelah migrasi.
- [ ] **Step 2: Jalankan test, pastikan gagal** — `./gradlew :app:testDebugUnitTest --tests "id.ai.aria.data.settings.ChatModeTest"`, Expected: FAIL.
- [ ] **Step 3: Implementasikan** `ChatMode`/`ModeProfile`/migrasi; ganti UI pilihan preset di `ModeScreen` dan onboarding menjadi dua pilihan Daily/Coding dengan deskripsi singkat sesuai Global Constraints; saklar lanjutan tetap ditampilkan.
- [ ] **Step 4: Jalankan test task ini + test penuh**, pastikan lolos.
- [ ] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(mode): replace presets with Daily/Coding profiles`.

### Task 6: Mode tersimpan per chat dan per agent

**Files:**
- Modify: `app/src/main/java/id/ai/aria/data/db/Entities.kt` (`ChatEntity.mode: String? = null` dengan `@ColumnInfo(defaultValue = "DAILY")`, plus `projectPath: String? = null` untuk folder proyek Coding)
- Modify: `app/src/main/java/id/ai/aria/data/db/AppDatabase.kt` (version 12 → 13, `AutoMigration(from = 12, to = 13)`)
- Modify: `app/src/main/java/id/ai/aria/data/settings/AgentSettings.kt` (`AgentProfile.mode: ChatMode = ChatMode.DAILY`)
- Modify: UI pemilih mode pada chat/agent (titik masuk persisnya diverifikasi saat eksekusi: cari tempat `agentId` chat diubah dan layar edit agent; catat file yang dipilih di laporan fase)
- Test: `app/src/test/java/id/ai/aria/data/settings/AgentModeTest.kt` (baru) + test migrasi Room bila pola test migrasi sudah ada di repo (verifikasi; bila belum ada, tulis test serialisasi `AgentProfile` lama tanpa field `mode` harus terbaca sebagai `DAILY`)

**Interfaces:**
- Consumes: `ChatMode` dari Task 5; `AgentSettings.forChat(agentId)`.
- Produces: `fun resolveMode(chat: ChatEntity?, agent: AgentProfile): ChatMode` — mode chat bila diset, selain itu mode agent. Chat lama (kolom baru bernilai default) terbaca `DAILY` kecuali agent-nya `CODING` hasil migrasi Task 5 (Review Focus #4).

- [ ] **Step 1: Tulis test gagal** — resolusi chat-menang-atas-agent, agent dipakai bila chat null, JSON agent lama tanpa `mode` terbaca `DAILY`.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** kolom, migrasi, field agent, dan pemilih mode di UI (dua pilihan Daily/Coding; mengganti mode chat tidak menghapus riwayat dan tidak mereset tool yang sudah terbuka di chat itu).
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(mode): store Daily/Coding per chat and agent`.

### Task 7: Terapkan profil mode ke run (tool, environment, batas, prompt, folder proyek)

**Files:**
- Modify: `app/src/main/java/id/ai/aria/conversation/ConversationRunner.kt` (resolusi mode per run, prompt coding, batas hasil tool)
- Modify: `app/src/main/java/id/ai/aria/tools/ToolOutputOverflow.kt` (batas per run, bukan konstanta tunggal)
- Modify: `app/src/main/java/id/ai/aria/feature/mode/ModeTools.kt` (visibilitas default per mode)
- Test: `app/src/test/java/id/ai/aria/feature/mode/ModeProfileApplyTest.kt` (baru), perbarui `app/src/test/java/id/ai/aria/tools/ToolOutputOverflowTest.kt`

**Interfaces:**
- Consumes: `ModeProfile` (Task 5), `resolveMode` (Task 6), `OpenedTools` (Task 4).
- Produces:
  - Di Daily dengan saklar default: tool shell (`run_command`, `stop_command`, `run_python`), tool MCP, dan multi-agent tidak tampil di specs maupun katalog deferred; menyalakan saklar lanjutan menampilkannya kembali. Kontrol HP, web, memori, reminder/alarm, dan file ringan tetap tersedia (reminder/alarm tetap deferred, dibuka lewat `search_tools`).
  - Di Coding: tool coding langsung aktif — `run_command` dan tool file core seperti biasa, ditambah `stop_command` dan `run_python` terbuka sejak awal chat (masuk `opened` saat chat Coding pertama dijalankan); environment default run adalah Linux.
  - Batas hasil tool per run: `ToolOutputOverflow.bound(call, outcome, maxChars)` dengan `maxChars` dari profil (Daily 12.000, Coding 24.000); pemanggil lama memakai default 12.000.
  - `read_path` menerima `max_chars` dari profil (Daily 16.000, Coding 32.000) bila model tidak menyebutnya.
  - Prompt coding: blok tambahan di system prompt hanya untuk mode Coding, berisi instruksi kerja proyek (baca struktur dulu, ubah seminimal mungkin, jalankan test/build yang relevan, laporkan hasil apa adanya) dan folder proyek chat bila diset (`projectPath`); folder proyek menjadi direktori kerja awal sesi Linux chat itu.

- [ ] **Step 1: Tulis test gagal** — visibilitas tool Daily vs Coding dengan saklar default dan saklar dinyalakan; batas overflow 12k vs 24k; `max_chars` default `read_path` per mode; blok prompt coding hanya muncul di Coding.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** penerapan profilnya; pastikan mode tidak mengubah permission yang diset manual per tool oleh pengguna (saklar dan permission manual menang atas default mode).
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Gerbang fase 2** — build debug, serahkan ke al: chat Daily (shell tidak terlihat model), chat Coding (Linux default, folder proyek, batas lebih longgar), ganti mode chat yang sudah ada, saklar lanjutan dinyalakan di Daily. **Berhenti. Fase 3 hanya dimulai atas perintah al.**
- [ ] **Step 6: Commit** (hanya atas perintah eksplisit al): pesan `feat(mode): apply Daily/Coding profiles to runs`.

---

## Fase 3 — Auto-compact ambang token, model bantu, budget run

Hasil fase: auto-compact bisa dimatikan atau memakai ambang 64k/128k/256k/512k dengan pengaman 85%, compaction/judul memakai model bantu dengan fallback berurutan, budget run bisa diatur manual (default tanpa batas). Berhenti di build debug untuk diuji al.

### Task 8: Ambang auto-compact sebagai pengaturan

**Files:**
- Modify: `app/src/main/java/id/ai/aria/data/settings/ChatSettings.kt` (ganti `autoCompact: Boolean` menjadi `autoCompactThreshold: Int?` dengan migrasi: `true` → `128_000`, `false` → `null`/mati)
- Modify: `app/src/main/java/id/ai/aria/conversation/ContextCompaction.kt`
- Modify: `app/src/main/java/id/ai/aria/conversation/ConversationRunner.kt` (`maybeAutoCompact` memakai ambang; mode Coding memakai 128.000 dari profil bila pengaturan global belum diubah pengguna — aturan persis: ambang efektif = ambang profil Coding bila mode Coding, selain itu ambang pengaturan global)
- Modify: `app/src/main/java/id/ai/aria/feature/settings/ChatSettingsScreen.kt` (pemilih Mati/64k/128k/256k/512k)
- Test: perbarui `app/src/test/java/id/ai/aria/conversation/ContextCompactionTest.kt`

**Interfaces:**
- Consumes: `ContextMeter.usedBy/limitFor` yang sudah dipakai `maybeAutoCompact`.
- Produces: `fun ContextCompaction.shouldAutoCompact(used: Int?, limit: Int, threshold: Int?): Boolean` — `false` bila `threshold == null`; selain itu `used >= min(threshold, (limit * 0.85).toInt())`. Konstanta opsi: `AUTO_COMPACT_OPTIONS = listOf(null, 64_000, 128_000, 256_000, 512_000)`.

- [ ] **Step 1: Tulis test gagal** — mati tidak pernah memicu; ambang 64k memicu di 64.000 walau window besar; window kecil (mis. 100k) memicu di 85.000 walau ambang 512k; `used` null/0 tidak memicu; migrasi Boolean lama.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** pengaturan, pemicu, dan UI pemilihnya. `compactSuggestAt` (saran manual) tidak diubah.
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(context): auto-compact token thresholds`.

### Task 9: Model bantu untuk compaction/judul + fallback berurutan

**Files:**
- Modify: `app/src/main/java/id/ai/aria/data/settings/ChatSettings.kt` (tambah `auxiliaryModel: ModelSelection? = null`)
- Modify: `app/src/main/java/id/ai/aria/conversation/ConversationRunner.kt` (`summarize` memilih model; `ChatTitler` menerima model bantu)
- Modify: `app/src/main/java/id/ai/aria/conversation/ChatTitler.kt`
- Modify: `app/src/main/java/id/ai/aria/feature/settings/ChatSettingsScreen.kt` (pemilih model bantu; pakai komponen pemilih model yang sudah ada — verifikasi namanya saat eksekusi)
- Create: `app/src/main/java/id/ai/aria/conversation/CompactionFallback.kt` (logika urutan fallback murni, bisa di-unit-test)
- Test: `app/src/test/java/id/ai/aria/conversation/CompactionFallbackTest.kt` (baru)

**Interfaces:**
- Consumes: `ModelSelection`, jalur `streamResilient` dan `chats.appendCompaction` yang sudah ada di `summarize`.
- Produces:
  - Bila `auxiliaryModel` diset, compaction dan judul memakai model itu; bila tidak, perilaku sekarang (model chat) dipertahankan.
  - Urutan fallback persis: coba model bantu → bila gagal dengan kegagalan spesifik model bantu (model tidak ditemukan/tidak mendukung, provider menolak model itu, output kosong) coba model utama **sekali** → bila itu pun gagal, deterministic: ringkasan dibuat lokal dari riwayat tanpa panggilan model (judul chat bila ada + pesan user terakhir + daftar tool yang pernah dipanggil), disimpan lewat `appendCompaction` yang sama agar riwayat tetap bisa dilanjutkan.
  - Kegagalan umum (jaringan putus, timeout, dibatalkan pengguna) tidak naik ke model utama dan tidak ke deterministic; compaction dilewati seperti perilaku best-effort sekarang dan run berlanjut dengan riwayat utuh (Review Focus #5).
  - Klasifikasi kegagalan sebagai fungsi murni `fun isAuxiliarySpecific(error: Throwable): Boolean` di `CompactionFallback.kt`, dengan daftar tipe/pesan yang dikenali ditulis eksplisit di kode dan test.

- [ ] **Step 1: Tulis test gagal** — sukses di model bantu tidak menyentuh model utama; kegagalan spesifik naik ke model utama sekali lalu deterministic; kegagalan jaringan berhenti tanpa fallback; deterministic menghasilkan teks tidak kosong dari riwayat contoh.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** pilihan model, fallback, dan UI pemilihnya.
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(context): auxiliary model for compaction and titles with fallback`.

### Task 10: Budget run manual, default tanpa batas

**Files:**
- Modify: `app/src/main/java/id/ai/aria/data/settings/ChatSettings.kt` (tambah `runBudgetTokens: Int? = null`)
- Modify: `app/src/main/java/id/ai/aria/conversation/ConversationRunner.kt` (hitung token run berjalan dari usage yang sudah dilaporkan; berhenti sebelum panggilan model berikutnya bila budget terlampaui)
- Modify: `app/src/main/java/id/ai/aria/feature/settings/ChatSettingsScreen.kt` (input budget, kosong = tanpa batas)
- Test: `app/src/test/java/id/ai/aria/conversation/RunBudgetTest.kt` (baru; ekstrak keputusan berhenti ke fungsi murni bila perlu)

**Interfaces:**
- Consumes: usage per ronde yang sudah dikumpulkan runner (footer token/cache dari `feat/context-diet`).
- Produces: `fun shouldStopForBudget(spentTokens: Int, budgetTokens: Int?): Boolean` — `false` bila budget null; run yang berhenti karena budget menyimpan pesan penutup yang jelas di chat (bukan error), hasil tool yang sudah selesai tetap tersimpan, dan tidak ada panggilan model tambahan setelah budget terlampaui (Review Focus #5).

- [ ] **Step 1: Tulis test gagal** — budget null tidak pernah berhenti; budget terlampaui berhenti sebelum ronde berikutnya; budget tepat sama dengan pemakaian berhenti.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** penghitungan dan penghentiannya.
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Gerbang fase 3** — build debug, serahkan ke al: atur ambang 64k dan picu compaction, set model bantu murah, set budget kecil dan lihat run berhenti rapi, matikan auto-compact. **Berhenti. Fase 4 hanya dimulai atas perintah al.**
- [ ] **Step 6: Commit** (hanya atas perintah eksplisit al): pesan `feat(context): manual run budget, unlimited by default`.

---

## Fase 4 — `run_command` multi-environment dan backend web gabungan

Hasil fase: satu `run_command` bisa memilih environment per panggilan dengan izin per environment; `web_search`/`read_webpage` berbagi backend bila penyedia mendukung search+extract. Berhenti di build debug untuk diuji al.

### Task 11: Parameter `environment` pada `run_command` + izin per environment

**Files:**
- Modify: `app/src/main/java/id/ai/aria/tools/system/RunCommandTool.kt`
- Modify: `app/src/main/java/id/ai/aria/data/settings/ToolSettings.kt` (`AccessSettings` tambah `environmentPermissions: Map<ShellMode, ToolPermission> = emptyMap()`; kosong berarti mengikuti permission `run_command` yang sekarang)
- Modify: `app/src/main/java/id/ai/aria/tools/ToolRegistry.kt` atau jalur approval yang sudah ada (`conversation/ToolApprovals.kt` — verifikasi titik persisnya saat eksekusi) agar izin per environment ditegakkan sebelum eksekusi
- Test: `app/src/test/java/id/ai/aria/tools/system/RunCommandEnvironmentTest.kt` (baru)

**Interfaces:**
- Consumes: `ShellAccess.shell(mode)`/`status(mode, probeRoot)`, `ShellMode`, sesi Linux persisten per chat yang sudah ada, profil mode (Task 7) untuk environment default.
- Produces:
  - Parameter opsional `environment` dengan nilai persis `sandbox`/`linux`/`termux`/`shizuku`/`root`; kosong memakai default (profil mode, lalu `AccessSettings.shell`).
  - Deskripsi spec `run_command` hanya menyebut environment yang siap (`status == READY`, root hanya bila sudah terverifikasi tanpa memicu prompt root baru) dan diizinkan (permission per environment bukan `OFF`); deskripsi dibangun saat specs diminta, bukan statis.
  - Memanggil environment yang tidak siap/tidak diizinkan → error yang menyebut environment yang tersedia, tanpa menjalankan perintah di environment lain secara diam-diam.
  - Perintah di environment non-Linux tidak mereset sesi Linux persisten chat itu (cwd/env sesi Linux tetap setelahnya).

- [ ] **Step 1: Tulis test gagal** — pemetaan nama→`ShellMode`, kosong memakai default mode, environment tidak siap ditolak, permission `OFF` per environment menolak walau `run_command` umum `AUTO`, daftar environment di deskripsi hanya yang siap+diizinkan.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** parameter, deskripsi dinamis, dan penegakan izinnya. UI pengaturan izin per environment ditaruh di layar access/tools yang sudah ada (verifikasi file persisnya saat eksekusi; catat di laporan fase).
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Commit** (hanya atas perintah eksplisit al): pesan `feat(shell): per-call environment selection in run_command`.

### Task 12: Backend web gabungan search+extract

**Files:**
- Modify: `app/src/main/java/id/ai/aria/tools/web/SearchBackends.kt` (`WebSearcher`)
- Modify: `app/src/main/java/id/ai/aria/tools/web/PageFetcher.kt`
- Modify: `app/src/main/java/id/ai/aria/data/settings/ToolSettings.kt` (hanya bila perlu menandai penyedia gabungan; jangan hapus `SearchBackend`/`FetchBackend` yang ada)
- Test: perbarui `app/src/test/java/id/ai/aria/tools/web/PageFetcherTest.kt` dan `CustomSearchApiTest.kt`, tambah kasus backend gabungan

**Interfaces:**
- Consumes: `SearchSettings`, `FetchSettings`, `WebSearchTool`/`ReadWebpageTool` yang tetap dua tool terpisah.
- Produces: satu titik konfigurasi penyedia: bila penyedia terpilih mendukung search+extract (mis. custom API yang sama untuk keduanya, atau reader yang sama), `web_search` dan `read_webpage` memakai kredensial/endpoint yang sama tanpa pengguna mengisi dua kali; bila tidak mendukung, jalur sekarang dipertahankan persis. Penyedia mana yang dianggap gabungan diverifikasi dari kode backend yang ada saat eksekusi dan ditulis eksplisit di laporan fase — jangan menambah penyedia baru di luar yang sudah didukung kode.

- [ ] **Step 1: Tulis test gagal** — konfigurasi gabungan dipakai kedua tool; konfigurasi terpisah lama tetap bekerja; kegagalan extract tidak mengubah hasil search.
- [ ] **Step 2: Jalankan test, pastikan gagal.**
- [ ] **Step 3: Implementasikan** penyatuan backend-nya.
- [ ] **Step 4: Jalankan test penuh**, pastikan lolos.
- [ ] **Step 5: Gerbang fase 4 (akhir rencana)** — build debug, serahkan ke al: `run_command` di Linux lalu Shizuku dalam chat Coding yang sama dan sesi Linux tidak reset, environment yang belum siap tidak ditawarkan model, web search + baca halaman dengan satu konfigurasi penyedia. Laporkan ringkasan keempat fase. **Merge/push/release hanya atas perintah eksplisit al.**
- [ ] **Step 6: Commit** (hanya atas perintah eksplisit al): pesan `feat(web): unify search and extract backend when provider supports both`.

---

## Catatan Verifikasi Saat Eksekusi

Hal berikut sengaja tidak dikunci rencana ini karena harus dibaca dari kode pada saat task-nya dikerjakan; agen pelaksana wajib memverifikasi dan mencatat hasilnya di laporan fase, bukan mengarang:

- Pemilik state tool terbuka per chat yang paling tepat (`ConversationRunner` vs `ToolRegistry`) — Task 4.
- Titik UI pemilih mode per chat/agent dan layar edit agent — Task 6.
- Komponen pemilih model yang sudah ada untuk dipakai ulang model bantu — Task 9.
- Titik penegakan approval untuk izin per environment dan layar pengaturan access — Task 11.
- Penyedia web mana yang benar-benar mendukung search+extract di kode saat ini — Task 12.
- Daftar lengkap pemakai `ModePreset` dan penyebutan `list_files`/`read_file` di string resource/UI — Task 3 dan Task 5.
