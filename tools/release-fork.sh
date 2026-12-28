#!/usr/bin/env bash
# Makes a release of this fork that Morphe Manager can install.
#
#   tools/release-fork.sh VERSION "One-line description"             build and prepare the files, nothing leaves the machine
#   tools/release-fork.sh VERSION "One-line description" --publish   also commit, tag, upload and push main
#
# VERSION is Forsigh's version plus a fourth number: 0.30.82.1, 0.30.82.2, then 0.30.83.1. Morphe orders
# these correctly, and a "-" would make it a pre-release. CHANGELOG.md needs an entry for it first.
# Morphe reads patches-bundle.json on main, so main is pushed last, once the file it names is online.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:?version}; description=${2:?description}; publish=${3:-}
repo=timopetric/waze-patches
bundle=patches/build/libs/patches-$version.mpp

[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "version must look like 0.30.82.1"; exit 1; }
grep -qF "## [$version](https://github.com/$repo/releases/tag/v$version)" CHANGELOG.md || { echo "CHANGELOG.md has no entry for $version"; exit 1; }
if [[ $publish == --publish ]]; then
  [[ $(git branch --show-current) == main ]] || { echo "publish from main"; exit 1; }
  [[ -z $(git status --porcelain) ]] || { echo "commit your changes first"; exit 1; }
  git fetch -q origin main
  git merge-base --is-ancestor origin/main HEAD || { echo "origin/main has commits you don't have"; exit 1; }
  ! gh release view "v$version" --repo "$repo" >/dev/null 2>&1 || { echo "v$version is already released"; exit 1; }
fi

sed -i "s/^version = .*/version = $version/" gradle.properties
sed -i "s/VALUE = \".*\"/VALUE = \"$version\"/" patches/src/main/kotlin/io/github/forsigh/waze/Version.kt
./gradlew verifyVersion generatePatchesList buildAndroid --console=plain -q
[[ -s $bundle ]] || { echo "no $bundle"; exit 1; }

VERSION=$version DESCRIPTION=$description REPO=$repo python3 - <<'PY'
import datetime, json, os
version, repo = os.environ["VERSION"], os.environ["REPO"]
manifest = {
    "created_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S"),
    "description": os.environ["DESCRIPTION"],
    "download_url": f"https://github.com/{repo}/releases/download/v{version}/patches-{version}.mpp",
    "signature_download_url": "",
    "version": version,
    "page_url": f"https://github.com/{repo}/releases/tag/v{version}",
}
for path in ("patches-bundle.json", "stable/patches-bundle.json"):
    with open(path, "w", encoding="utf-8") as f:
        f.write(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
with open("patches-list.json", encoding="utf-8") as f:
    patches = json.load(f)
patches["version"] = version
with open("patches-list.json", "w", encoding="utf-8") as f:
    f.write(json.dumps(patches, indent=2, ensure_ascii=False) + "\n")
PY
python3 .github/scripts/generate_patches_readme.py "$repo" main patches-list.json README.md
sha256sum "$bundle"

if [[ $publish != --publish ]]; then
  echo "Prepared $version. Nothing was published."
  exit 0
fi
git commit -qam "Release $version"
git tag "v$version"
git push -q origin "v$version"
notes=$(awk -v v="## [$version]" 'index($0, v) == 1 {on = 1; next} on && /^## \[/ {exit} on' CHANGELOG.md)
gh release create "v$version" "$bundle" --repo "$repo" --title "$version" --notes "$notes" --verify-tag
curl -sfIL -o /dev/null "https://github.com/$repo/releases/download/v$version/patches-$version.mpp"
git push -q origin main
echo "Published https://github.com/$repo/releases/tag/v$version"
