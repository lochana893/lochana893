#!/bin/sh
# Rebuilds the bundled yt-dlp from the official PyPI packages (pip checks their hashes).
# The app also updates its own copy on the phone, so this only refreshes what new installs start with.
set -eu
out="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/res/raw/ytdlp"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
python3 -m pip install --quiet --disable-pip-version-check --no-deps --no-compile --only-binary :all: --target "$work/app" yt-dlp yt-dlp-ejs
rm -rf "$work/app/bin" "$work/app/share"
printf 'import yt_dlp\n\nif __name__ == "__main__":\n    yt_dlp.main()\n' > "$work/app/__main__.py"
python3 -m zipapp "$work/app" --compress --output "$out"
python3 "$out" --version
