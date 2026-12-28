#!/bin/bash
# Run on an x86_64 Linux builder. Cache only hash-checked packages.
set -euo pipefail
cd "$(dirname "$0")"
cache=${1:?Provide an absolute build cache path}
mkdir -p "$cache"
while read -r hash path; do
    [[ $hash == "#" ]] && continue
    file="$cache/${path##*/}"
    if ! echo "$hash  $file" | sha256sum -c - 2>/dev/null; then
        curl -fSL --retry 3 "https://deb.debian.org/$path" -o "$file.part"
        echo "$hash  $file.part" | sha256sum -c -
        mv "$file.part" "$file"
    fi
done < debian.sha256
