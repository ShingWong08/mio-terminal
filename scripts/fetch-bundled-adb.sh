#!/usr/bin/env bash
# Downloads the adb that ships inside the APK from an adb-for-arm64 GitHub release, verifies it
# against the release's SHA256SUMS and checks the ELF header, then installs:
#   app/src/main/jniLibs/arm64-v8a/libadb.so   the executable (named lib*.so so Android extracts it)
#   app/src/main/assets/licenses/adb/          license texts from adb-arm64-v8a.zip
#   app/src/main/assets/bundled-adb.json       release tag, title and SHA-256
#
#   scripts/fetch-bundled-adb.sh [TAG]        (default: latest; REPO overrides the repository)
#
# Linux counterpart of scripts/fetch-bundled-adb.ps1. Needs curl, jq, sha256sum, unzip, od.
set -euo pipefail

repo="${REPO:-ShingWong08/adb-for-arm64}"
tag="${1:-latest}"
project="$(cd "$(dirname "$0")/.." && pwd)"
jni="$project/app/src/main/jniLibs/arm64-v8a"
assets="$project/app/src/main/assets"

if [ "$tag" = latest ]; then api="https://api.github.com/repos/$repo/releases/latest"; else api="https://api.github.com/repos/$repo/releases/tags/$tag"; fi
auth=()
[ -n "${GH_TOKEN:-}" ] && auth=(-H "Authorization: Bearer $GH_TOKEN")

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

curl -fsSL "${auth[@]}" -H 'Accept: application/vnd.github+json' "$api" -o "$work/release.json"
release_tag="$(jq -r .tag_name "$work/release.json")"
release_name="$(jq -r .name "$work/release.json")"
for name in adb adb-arm64-v8a.zip SHA256SUMS; do
  url="$(jq -r --arg n "$name" '.assets[] | select(.name == $n) | .browser_download_url' "$work/release.json")"
  [ -n "$url" ] || { echo "release $release_tag has no asset named $name" >&2; exit 1; }
  curl -fsSL -o "$work/$name" "$url"
done

(cd "$work" && grep -E ' \*?(adb|adb-arm64-v8a\.zip)$' SHA256SUMS | sha256sum -c -)

# ELF64, little-endian, ET_DYN (PIE, required for loading through the linker), EM_AARCH64.
header="$(od -An -tx1 -N20 "$work/adb" | tr -d ' \n')"
[ "${header:0:8}" = 7f454c46 ] || { echo "adb is not an ELF file" >&2; exit 1; }
[ "${header:8:2}" = 02 ] || { echo "adb is not 64-bit" >&2; exit 1; }
[ "${header:10:2}" = 01 ] || { echo "adb is not little-endian" >&2; exit 1; }
[ "${header:32:4}" = 0300 ] || { echo "adb is not position-independent (ET_DYN)" >&2; exit 1; }
[ "${header:36:4}" = b700 ] || { echo "adb is not an AArch64 binary" >&2; exit 1; }

mkdir -p "$jni" "$assets"
install -m 0755 "$work/adb" "$jni/libadb.so"
rm -rf "$assets/licenses/adb"
mkdir -p "$work/zip" "$assets/licenses"
unzip -q "$work/adb-arm64-v8a.zip" -d "$work/zip"
cp -r "$work/zip/licenses" "$assets/licenses/adb"
cp "$work/zip/BUILD-INFO.txt" "$assets/licenses/adb/BUILD-INFO.txt"

sha="$(sha256sum "$work/adb" | cut -d' ' -f1)"
jq -n --arg repo "$repo" --arg tag "$release_tag" --arg title "$release_name" --arg sha256 "$sha" \
  '{repo: $repo, tag: $tag, title: $title, sha256: $sha256}' >"$assets/bundled-adb.json"

echo "Bundled adb: $release_name"
echo "  sha256 $sha"
