#!/usr/bin/env bash
# Makes the single-file libraries that plugins can require (see docs/api-contract.md) from their npm packages.
# The result is committed; run this only to change a version. Needs node and a network.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=$here/../../android/data/lx/src/main/resources/plugin-libs
work=${INK_PLUGIN_LIBS:-$HOME/.cache/ink-music-plugin-libs}
mkdir -p "$work" "$out"
cp "$here/package.json" "$work/"
if [ -f "$here/package-lock.json" ]; then cp "$here/package-lock.json" "$work/"; (cd "$work" && npm ci --ignore-scripts --no-audit --no-fund)
else (cd "$work" && npm install --ignore-scripts --no-audit --no-fund); cp "$work/package-lock.json" "$here/"; fi
cd "$work"
for name in buffer cheerio webdav; do
  echo "module.exports = require('$name')" > "$name.entry.js"
  # the engine has no browser and no Node: the browser builds, as CommonJS, and an old enough syntax for QuickJS
  npx esbuild "$name.entry.js" --bundle --minify --format=cjs --platform=browser --main-fields=browser,main,module \
    --target=es2020 --legal-comments=none --charset=utf8 --define:global=globalThis --metafile="$name.meta.json" --outfile="$out/$name.js"
done
node "$here/licences.js" "$work" "$out/LICENSES.txt"
ls -la "$out"
