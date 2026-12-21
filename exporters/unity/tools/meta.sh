#!/bin/sh
# The .meta files of the UPM package (E9). Unity ignores an asset that has no .meta file when it sits in an immutable
# folder (a package installed from a tarball or a git URL), and the guid of a script is what a scene holds to find it, so the
# package carries a .meta for every file and folder, with a guid that never changes: the MD5 of the path
# `<package name>/<path inside the package>`. Nothing here is random and nothing reads a clock.
#
#   meta.sh --write <package folder>   writes every .meta and removes the ones that name nothing
#   meta.sh --check <package folder>   exits 1 when a .meta is missing, stale or not the one --write would give
set -eu

mode=${1:-}
root=${2:-}
if [ "$mode" != "--write" ] && [ "$mode" != "--check" ]; then
  echo "usage: meta.sh --write|--check <package folder>" >&2
  exit 2
fi
if [ ! -d "$root" ]; then
  echo "meta: not a folder: $root" >&2
  exit 2
fi
export LC_ALL=C
pkg=$(basename "$root")
cd "$root"

# The text of the .meta of one entry: $1 its path inside the package, $2 `d` for a folder or `f` for a file.
body() {
  guid=$(printf '%s' "$pkg/$1" | md5sum | cut -d' ' -f1)
  printf 'fileFormatVersion: 2\nguid: %s\n' "$guid"
  if [ "$2" = d ]; then
    printf 'folderAsset: yes\nDefaultImporter:\n  externalObjects: {}\n  userData:\n  assetBundleName:\n  assetBundleVariant:\n'
    return
  fi
  case "$1" in
    *.cs) printf 'MonoImporter:\n  externalObjects: {}\n  serializedVersion: 2\n  defaultReferences: []\n  executionOrder: 0\n  icon: {instanceID: 0}\n  userData:\n  assetBundleName:\n  assetBundleVariant:\n' ;;
    *.asmdef) printf 'AssemblyDefinitionImporter:\n  externalObjects: {}\n  userData:\n  assetBundleName:\n  assetBundleVariant:\n' ;;
    package.json) printf 'PackageManifestImporter:\n  externalObjects: {}\n  userData:\n  assetBundleName:\n  assetBundleVariant:\n' ;;
    *) printf 'TextScriptImporter:\n  externalObjects: {}\n  userData:\n  assetBundleName:\n  assetBundleVariant:\n' ;;
  esac
}

bad=0
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT

find . -mindepth 1 ! -name '*.meta' | sort | while IFS= read -r entry; do
  rel=${entry#./}
  kind=f
  if [ -d "$entry" ]; then kind=d; fi
  body "$rel" "$kind" > "$tmp"
  if [ "$mode" = "--write" ]; then
    cat "$tmp" > "$entry.meta"
  elif [ ! -f "$entry.meta" ]; then
    echo "meta: missing $rel.meta"
    echo 1 > "$tmp.bad"
  elif ! cmp -s "$tmp" "$entry.meta"; then
    echo "meta: $rel.meta is not the one that --write gives"
    echo 1 > "$tmp.bad"
  fi
done

find . -mindepth 1 -name '*.meta' | sort | while IFS= read -r entry; do
  rel=${entry#./}
  if [ ! -e "${entry%.meta}" ]; then
    if [ "$mode" = "--write" ]; then
      rm -f "$entry"
      echo "meta: removed stale $rel"
    else
      echo "meta: stale $rel names nothing"
      echo 1 > "$tmp.bad"
    fi
  fi
done

if [ -f "$tmp.bad" ]; then
  rm -f "$tmp.bad"
  exit 1
fi
if [ "$mode" = "--check" ]; then echo "meta: every file and folder of $pkg has its .meta"; fi
