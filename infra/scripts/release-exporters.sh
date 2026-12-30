#!/bin/sh
# X21: puts the exporter assets next to the installers of the release and adds their lines to
# desktop/release/SHA256SUMS.txt (docs/exporters.md section 8). Run by `make release-exporters`, after
# `make release-build` has written the sums file and after `make -C exporters package package-godot3 package-unreal package-renpy package-unity package-monogame` have written the assets.
#
#   release-exporters.sh <version> [<dist folder>]
#
# The assets are shipcheck-godot-<version>.zip, shipcheck-godot3-<version>.zip (X26), shipcheck-unreal-<version>.zip (X27, source only), shipcheck-renpy-<version>.zip (X28), shipcheck-unity-<version>.tgz (X22) and shipcheck-monogame-<version>.zip (X29, source only); nothing here publishes
# anywhere (the release is a draft, GitHub only).
# Idempotent: a line for the same file name is replaced, never repeated. Lines stay sorted by name, as the
# packaging step writes them ("<sha256>  <name>").
set -eu

version=${1:?usage: release-exporters.sh <version> [<dist folder>]}
dist=${2:-exporters/dist}
out=desktop/release
sums=$out/SHA256SUMS.txt
LC_ALL=C
export LC_ALL

# The asset names are built from the version, so it must be four numbers joined by dots.
case $version in
*[!0-9.]* | .* | *. | *..* | *.*.*.*.*)
	echo "release-exporters: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2
	exit 1
	;;
*.*.*.*) ;;
*)
	echo "release-exporters: '$version' is not MAJOR.MINOR.PATCH.BUILD" >&2
	exit 1
	;;
esac

if [ ! -f "$sums" ]; then
	echo "release-exporters: $sums is missing; run make release-build first" >&2
	exit 1
fi

assets="shipcheck-godot-$version.zip shipcheck-godot3-$version.zip shipcheck-unreal-$version.zip shipcheck-renpy-$version.zip shipcheck-unity-$version.tgz shipcheck-monogame-$version.zip"

# Every asset must exist before anything is copied or summed: never half a release.
for name in $assets; do
	if [ ! -f "$dist/$name" ]; then
		echo "release-exporters: $dist/$name is missing; make -C exporters package package-godot3 package-unreal package-renpy package-unity package-monogame writes it" >&2
		exit 1
	fi
done

for name in $assets; do
	cp "$dist/$name" "$out/$name"
	sum=$(sha256sum "$out/$name" | cut -d ' ' -f 1)
	tmp=$sums.tmp
	# Sorted by name in byte order, as sha256Sums of desktop/packaging/lib.mjs does: decorate with the name
	# first (a tab separates it), sort the whole line in the C locale, undecorate. Same on GNU and busybox.
	{ grep -v -F -- "  $name" "$sums" || true; printf '%s  %s\n' "$sum" "$name"; } \
		| sed 's/^\([0-9a-f]*\)  \(.*\)$/\2	\1  \2/' | sort | sed 's/^[^	]*	//' > "$tmp"
	mv "$tmp" "$sums"
	echo "release-exporters: $name $sum"
done
