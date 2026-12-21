#!/bin/sh
# `make -C exporters package-unity` (E9): writes shipcheck-unity-<version>.tgz into /dist, in the pinned .NET SDK image. The
# repository is mounted read-only under /repo. The version is the argument or, without one, the root VERSION file; the package
# must already carry it (`make version` writes Core/Version.cs and package.json), else the script refuses and writes nothing.
# The tarball is a UPM tarball (everything under `package/`), deterministic: sorted names, one fixed time, no owner, gzip
# without a name or a time. Only the kinds of file a package holds are taken; any other file is refused, never skipped.
set -eu

version=${1:-}
if [ -z "$version" ]; then
  version=$(tr -d ' \r\n' < /repo/VERSION)
fi
case "$version" in
  [0-9]*.[0-9]*.[0-9]*.[0-9]*) ;;
  *) echo "package-unity: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2; exit 1 ;;
esac
case "$version" in *[!0-9.]*|*..*|*.*.*.*.*) echo "package-unity: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2; exit 1 ;; esac
three=${version%.*}

src=/repo/exporters/unity/Packages/com.shipcheck.exporter
grep -q "public const string Value = \"$version\";" "$src/Core/Version.cs" || { echo "package-unity: Core/Version.cs does not say $version; run make version at the repository root" >&2; exit 1; }
grep -q "^  \"version\": \"$three\",\$" "$src/package.json" || { echo "package-unity: package.json does not say $three; run make version at the repository root" >&2; exit 1; }
cmp -s /repo/LICENSE "$src/LICENSE.md" || { echo "package-unity: LICENSE.md differs from the root LICENSE" >&2; exit 1; }

export LC_ALL=C
cd "$src"
sh /repo/exporters/unity/tools/meta.sh --check "$src" >/dev/null || { echo "package-unity: the .meta files are not current; run make -C exporters unity-meta" >&2; exit 1; }
list=$(mktemp)
find . -type f | sort > "$list"
while IFS= read -r file; do
  case "$file" in
    */.*) echo "package-unity: a hidden file is not shipped: $file" >&2; exit 1 ;;
    *.cs|*.asmdef|*.json|*.md|*.txt|*.meta) ;;
    *) echo "package-unity: a file that is not shipped: $file" >&2; exit 1 ;;
  esac
done < "$list"
out=/dist/shipcheck-unity-$version.tgz
tar --no-recursion --format=gnu --mtime='1980-01-01 00:00:00 UTC' --owner=0 --group=0 --numeric-owner --mode='u=rw,go=r' \
  --transform 's,^\./,package/,' -cf - -T "$list" | gzip -n -9 > "$out.partial"
mv "$out.partial" "$out"
echo "package-unity: wrote $out ($(wc -c < "$out") bytes, $(wc -l < "$list") files)"
