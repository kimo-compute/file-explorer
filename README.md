# File Manager

A lightweight, offline Android file manager focused on speed, simplicity and a
one-handed experience.

- **Rust core** (`rust-core/`): filesystem enumeration, classification, natural
  sorting, fuzzy search, file operations, and safe archive management
  (ZIP/TAR/TAR.GZ create + extract, RAR4/RAR5 extract).
- **Kotlin + Jetpack Compose** (`app/`): Android UI, permissions, lifecycle,
  intents, and the Rust bridge (Mozilla UniFFI).
- **No network, no analytics, no ads, no background services.**

## Why `MANAGE_EXTERNAL_STORAGE`?

A local file manager must browse, search, create, rename, move, copy and delete
files anywhere in the user's shared storage — not just one folder picked through
the Storage Access Framework. On Android 11+ that direct filesystem access is
provided by the `MANAGE_EXTERNAL_STORAGE` permission.

The app:

- Explains the permission on a dedicated screen before asking.
- Opens the per-app **All files access** Android Settings screen.
- Re-checks permission status on every resume and handles revocation by
  cancelling work and returning to the permission screen.
- Resolves the shared storage root through Android APIs
  (`Environment.getExternalStorageDirectory()`), never a hardcoded path.
- Never accesses other apps' private directories.

The filesystem boundary is a Kotlin interface (`FileSystemGateway`), so a
Storage Access Framework adapter can be introduced later without changing the
UI.

## Architecture

```text
app/src/main/kotlin/com/offline/filemanager/
├── MainActivity.kt              permission gate, explorer/search switching
├── FileManagerApp.kt            process-wide gateway (cache + search index)
├── platform/
│   ├── StorageRoot.kt           resolves shared storage root
│   ├── FileSystemGateway.kt     Kotlin/Rust boundary interface
│   ├── RustFileSystemGateway.kt UniFFI-backed implementation
│   └── FileOpener.kt            FileProvider content URIs for open/share
├── permissions/                 permission check, settings intent, UI
└── ui/
    ├── explorer/                explorer screen, ViewModel, action sheet, dialogs
    ├── search/                  fuzzy search screen + ViewModel
    ├── components/              file-type icons, thumbnails, formatting
    └── theme/                   black/white/grey Material 3 theme

rust-core/src/
├── lib.rs          UniFFI exports
├── archive/        format detection, safety, ZIP/TAR/GZIP/RAR backends,
│                   streaming create/extract, progress
├── scanner.rs      lazy single-directory scan + bounded LRU cache
├── entry.rs        FFI metadata record
├── file_types.rs   extension-based classification
├── sorting.rs      natural + metadata sorting
├── search.rs       Nucleo fuzzy search + on-demand discovery
├── operations.rs   create/rename/copy/move/delete with validation
├── cancellation.rs cooperative cancellation token
└── errors.rs       typed Rust errors
```

### Performance decisions

- Normal browsing reads only the current directory with `std::fs::read_dir`;
  it never recurses, never reads file contents, never computes folder sizes and
  never follows symlinks.
- Metadata is fetched once per entry and all sorting operates on that metadata.
- Recent directory listings live in a bounded Rust LRU cache (32 directories).
  Returning to a parent shows the cached listing immediately and refreshes it in
  the background.
- Full-storage search discovery runs only when search is first opened. It is
  cancellable, capped at 20,000 entries, and reused for the session. Mutations
  clear it so results stay accurate.
- Nucleo's matcher is reused; queries are debounced (140 ms) and stale searches
  are cancelled through Rust cancellation tokens.
- Compose `LazyColumn` uses stable path keys; rows are rendered lazily.
- Image thumbnails and APK icons are generated lazily only for composed rows.
  Images use `ThumbnailUtils` with cancellation signals on a 2-slot IO
  dispatcher; APK icons use `PackageManager` on a separate 1-slot dispatcher.
  Bitmaps live only in a 3 MB in-memory LRU cache keyed by path/mtime/size
  (no disk or database cache) and are cleared on folder change, screen
  disposal, backgrounding, and memory-pressure callbacks.
- Archive operations stream with 64 KB buffers, never load whole archives into
  RAM, enforce entry-count/size/storage limits, stage files as temp siblings,
  and check the cooperative cancellation token between chunks. ZIP defaults to
  DEFLATE level 1, uses Stored for already-compressed media/archives, and skips
  symlinks during creation/extraction.
- Release builds use LTO, single codegen unit, stripping, R8 and resource
  shrinking.

## Building

Requirements: JDK 17, Android SDK (platform 35, build-tools 35.0.0, NDK 27),
Rust with the `aarch64-linux-android` target, and `cargo-ndk`.

```bash
# 1. Test the Rust core (Linux)
cargo test --manifest-path rust-core/Cargo.toml

# 2. Cross-compile the Rust core for ARM64 Android
cd rust-core
cargo ndk -t arm64-v8a -o ../app/src/main/jniLibs build --release
cd ..

# 3. Build the APK
./gradlew assembleDebug
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`.
GitHub Actions (`.github/workflows/build.yml`) runs the same steps and uploads
that release APK as a workflow artifact.

The release APK with archive support is ~7.7 MB (the arm64 Rust library is
~4.8 MB, up from ~0.6 MB before archive backends). R8 removes unused code,
resources are shrunk, and the Rust library is LTO-optimized and stripped. The debug APK (~23 MB) is only
for local development — it is unminified and carries debug metadata, which is
also why debug scrolling is noticeably slower than release. The CI release
artifact is signed with the standard debug keystore so it can be installed
directly; replace that with a real release keystore for store distribution.

### Regenerating UniFFI Kotlin bindings

Bindings are checked in at `app/src/main/kotlin/uniffi/rust_core/rust_core.kt`.
After changing exported Rust APIs:

```bash
cargo build --manifest-path rust-core/Cargo.toml
cd rust-core
cargo run --bin uniffi-bindgen -- generate \
  --library target/debug/librust_core.so \
  --language kotlin \
  --out-dir ../app/src/main/kotlin
```

## Using the app

- Launch opens **Internal Storage** every time; the last directory is not
  remembered.
- Tap a folder to open it; tap a file to hand it to another app via a
  FileProvider content URI with a temporary read grant.
- Use the sort control in the header for name, date, size, type or extension
  sorting (folders first, natural ordering such as `file2` before `file10`).
  The same menu has a **Show hidden files** checkbox (hidden files are off by
  default).
- The bottom-right `+` expands into a compact diagonal fan with **Search** and
  **Create**. Tap outside or press Back to close it.
- **Long-press** enters multi-selection mode and selects the item. The header
  becomes a compact selection bar with **Select all / Deselect all**, the
  selected count, and a close button. Tap items to toggle them; Back or close
  exits selection mode.
- **Swipe left** (starting anywhere except the small left system-gesture
  edge, and travelling at least 72 dp) opens the individual contextual sheet.
  Horizontal/vertical axis arbitration ensures vertical scrolling always goes
  to the list; diagonal gestures are won by their dominant axis, and rightward
  swipes do nothing. In selection mode, swiping left on any row opens the
  batch sheet (Compress / Move / Delete) for all selected items. Long-press
  and swipe are independent gestures and do not trigger each other.
- Images show small square previews and `.apk` files show their launcher icon
  when available; all other files keep the monochrome file-type glyph. Rows
  render immediately with the generic icon and swap in thumbnails
  asynchronously without changing row height.
- Long filenames use extension-preserving middle truncation: the stem keeps its
  beginning and middle ellipsis, while recognized extensions (including
  compound ones like `.tar.gz`, `.tar.bz2`, `.tar.xz`) render as a separate,
  non-shrinking subtle label so the file format stays visible on narrow
  screens. Hidden files such as `.env` and files without extensions remain
  intact.
- **Compress** works on one folder/file or multiple selected items. ZIP (default,
  Fast level 1), TAR (uncompressed) and TAR.GZ are supported, created in the
  current directory with progress and Cancel.
- Archive files (ZIP, TAR, TAR.GZ, RAR) expose **Browse archive**, **Extract
  here**, and **Extract to…**. Extraction detects the format by signature,
  never silently overwrites (conflict dialog: Replace / Keep both / Skip),
  rejects traversal/absolute paths and symlinks, and reports progress.
- Batch Move uses the in-app folder picker, refuses moving a folder into itself,
  and reports partial failures by item.
- Delete always asks for explicit confirmation and is permanent — there is no
  recycle bin. Batch delete shows the selected count and lists any failed items.
- Individual files expose **Checksum**: generate a SHA-256 (default) or BLAKE3
  hash with progress and cancellation, or verify against a supplied 64-character
  hexadecimal hash. Hashing is streaming in the Rust core, never loads whole
  files into memory, runs only after explicit confirmation, and rejects files
  that change while being hashed.
- Search scans shared storage on demand and ranks filename matches with Nucleo.
  Selecting a folder navigates into it; selecting a file opens its containing
  folder and highlights the file.

## Archive notes and licensing

- RAR extraction uses `unrar-rs` (pure Rust, `crypto-rust` backend). RAR
  creation is intentionally unsupported. The required UnRAR license notice is
  distributed with the app at
  `app/src/main/assets/licenses/unrar-rs-LICENSE.txt`.
- Archive limits: 100,000 entries, 4 GiB per extracted file, 8 GiB total per
  extraction, plus a free-space check before extraction.
- Host unit tests cover ZIP/TAR/TAR.GZ round trips, Unicode names, empty
  folders, RAR4 stored extraction, traversal rejection, conflict policies,
  selected-entry extraction, corruption detection, cancellation, and ZIP
  stored-method selection. On-device throughput/memory benchmarks were not
  available in this build environment.

## Future expansion

The capability-based action system (`ActionCapability`) and `FileSystemGateway`
boundary leave room for viewers, storage analyzer, checksums, duplicate
detection and bookmarks without redesigning the explorer.
