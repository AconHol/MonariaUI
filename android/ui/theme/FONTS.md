# Bundled fonts

All under the SIL Open Font License 1.1 (https://openfontlicense.org); license texts in `licenses/`.
No app text uses a system font. On Android 10+ the fonts form one fallback chain (`Fonts.kt`); on 8–9 the first font
of each chain is used and anything it lacks falls back to the system.

**How they are stored.** The large fonts are in the APK as xz parts, `src/main/assets/fonts/`, written by
`tools/fonts/pack.py` (43.4 MB → 17.2 MB). `BundledFonts.kt` unpacks them once, behind the splash of the first start,
into `noBackupFilesDir/fonts/` and maps them from there. The bytes are the originals, so nothing drawn changes.
`index.txt` lists each font's size and the start of its SHA-256. To change or add one:

    python3 tools/fonts/pack.py --unpack <folder>     # the originals, checked
    python3 tools/fonts/pack.py <folder>              # writes the assets again

An update that changes a font gives it a new file name on the device; the old file is deleted.
`silkscreen.ttf` and `vt323.ttf` stay in `res/font`, and so does `widget_serif.ttf`: the letters of MONARIA from Noto
Serif at weight 400 (4 KB), because the paper widget can be drawn before the app has ever been opened.

| File | Source | Covers |
|---|---|---|
| `noto_serif_sc_vf.ttf` | Noto Serif SC, google/fonts `ofl/notoserifsc` (variable 200–900, full) | All 20 992 basic CJK, Ext-A (6 592), kana, Latin, CJK punctuation |
| `noto_serif_latin.ttf` | Noto Serif, `ofl/notoserif` (variable) | Latin extended (Vietnamese etc.), Greek, Cyrillic |
| `nanum_myeongjo.ttf`, `nanum_myeongjo_bold.ttf` | Nanum Myeongjo, `ofl/nanummyeongjo` | All 11 172 Hangul syllables |
| `noto_serif_thai.ttf`, `noto_naskh_arabic.ttf`, `noto_serif_hebrew.ttf`, `noto_serif_devanagari.ttf` | Noto, google/fonts | Thai, Arabic, Hebrew, Devanagari |
| `noto_emoji.ttf` | Noto Emoji (monochrome, variable) | 1 184 emoji, drawn in the screen's ink |
| `noto_symbols2.ttf`, `noto_symbols.ttf` | Noto Sans Symbols 2 / Symbols | Arrows, shapes, music signs, misc symbols |
| `fusion_pixel_12.otf` | Fusion Pixel Font 12px proportional zh_hans, TakWolf/fusion-pixel-font 2026.11.10 | C and D text: 19 546 CJK, Ext-A, kana, all Hangul, Latin; then the chain above |
| `silkscreen.ttf` | Silkscreen, `ofl/silkscreen` | Pixel labels (C, D) |
| `vt323.ttf` | VT323, `ofl/vt323` | C terminal UI digits |

Not covered: CJK Ext-B and later (very rare characters) show a box.
