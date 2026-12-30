# seo_kit — Blood helper for SEO AI

A small [Blood](https://github.com/anomalyco/blood) 0.0.28 package (native binary, ~220 KB) that mirrors the reply helpers the app uses:

- `seo_kit brief "text"` — first two sentences (short spoken answer)
- `seo_kit words "text"` — word count
- `seo_kit plain "text"` — strips simple Markdown markers for clean read-aloud text
- `seo_kit mentions "text" "open launch start"` — case-insensitive keyword check (command routing)

Build and test with the Blood compiler:

    blood check .
    blood test .
    blood build . --release -o seo_kit

Blood 0.0.28 compiles to native Linux/macOS/Windows and WebAssembly — it has no Android target, so the APK is Kotlin and this binary is attached separately to the release.
