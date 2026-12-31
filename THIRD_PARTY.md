# Third-party assets

Vendor glyphs in `app/src/main/res/drawable/ic_vendor_*.xml` are monochrome traces of the vendors' own marks. Trademarks belong to their owners and are used only to identify the model provider.

- [Simple Icons](https://github.com/simple-icons/simple-icons) (CC0-1.0): anthropic, gemini, meta, mistral, deepseek, qwen, moonshot, perplexity, minimax, bytedance, xiaomi, nvidia
- [Lobe Icons](https://github.com/lobehub/lobe-icons) (MIT, Copyright (c) LobeHub): openai, gemma, zai, xai, stepfun, cohere, microsoft, license text in `licenses/LobeIcons-MIT.txt`

# Fonts

- [Google Sans](https://github.com/googlefonts/googlesans) (SIL OFL 1.1, Copyright 2025 The Google Sans Project Authors): `app/src/main/res/font/google_sans.ttf`, license text in `licenses/GoogleSans-OFL.txt`

# Cursors

- [Bibata Cursor](https://github.com/ful1e5/Bibata_Cursor) (GPL-3.0, Copyright (c) ful1e5): the Modern and Original arrow outlines (`left_ptr`) and their hotspot, drawn by the phone use overlay in `app/src/main/java/id/ai/aria/feature/phoneuse/CursorShapes.kt`

# Sounds

- [Pixabay](https://pixabay.com) sound effects under the Pixabay Content License: soft app button tap sounds 2 and 5 by vadim_makes_sound, mouse click by universfield, in `app/src/main/res/raw/`

# Screenshots

- `docs/screenshots/assistant.png` shows a photograph by Cassidy James on Unsplash (CC0-1.0) behind the assistant sheet

# Libraries

- [dyn4j](https://github.com/dyn4j/dyn4j) (BSD-3-Clause, Copyright (c) William Bittle): 2D physics for the avatar knockout and the about screen playground, license text in `licenses/dyn4j-BSD-3.txt`
- [jlatexmath-android](https://github.com/noties/jlatexmath-android) (GPL-2.0-or-later, JLaTeXMath): LaTeX formula rendering in replies, notice in `licenses/JLaTeXMath-NOTICE.txt` and GNU GPL v2 text in `licenses/JLaTeXMath-GPL-2.0.txt`

# Native binaries

- [PRoot](https://github.com/proot-me/proot) (GPL-2.0-or-later, Copyright (C) 2015 STMicroelectronics), [talloc](https://talloc.samba.org) (LGPL-3.0-or-later) and [libandroid-shmem](https://github.com/termux/libandroid-shmem) (BSD-3-Clause), prebuilt for aarch64 Android as packaged by [Termux](https://github.com/termux/termux-packages): `libproot.so`, `libproot-loader.so`, `libtalloc.so` and `libandroid-shmem.so` in `app/src/main/jniLibs/arm64-v8a/`, started by the Linux shell in `app/src/main/java/id/ai/aria/system/shell/LinuxShell.kt` as separate processes, license texts in `licenses/PRoot-GPL-2.0.txt`, `licenses/talloc-LGPL-3.0.txt` (which incorporates the GNU GPL v3 text in the repository's [LICENSE](LICENSE)) and `licenses/libandroid-shmem-BSD-3.txt`

# Agent design

- [opencode](https://github.com/anomalyco/opencode) (MIT, Copyright (c) 2025 opencode): ideas behind the hidden working-style prompt layer chosen by model family, the `todo_write` and `edit_file` tools, cutting long tool output into a saved file, and the answer to unknown tool names; the texts are written anew, license text in `licenses/opencode-MIT.txt`

# License texts

`licenses/` holds the texts that have to accompany the copies shipped in the APK, next to the ones already there for Google Sans and opencode. The CC0-1.0 (Simple Icons, the Unsplash photograph) and Pixabay Content License terms do not require their text to accompany copies, so those texts are not included.
