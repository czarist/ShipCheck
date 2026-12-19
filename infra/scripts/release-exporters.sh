#!/bin/sh
# X21: puts the exporter assets next to the installers of the release and adds their lines to
# desktop/release/SHA256SUMS.txt (docs/exporters.md section 8). Run by `make release-exporters`, after
# `make release-build` has written the sums file and after `make -C exporters package` has written the asset.
#
#   release-exporters.sh <version> [<dist folder>]
#
# Today the only asset is shipcheck-godot-<version>.zip. The Unity tarball (shipcheck-unity-<version>.tgz)
# joins when E9 has a package target; nothing here publishes anywhere (the release is a draft, GitHub only).
# Idempotent: a line for the same file name is replaced, never repeated. Lines stay sorted by name, as the
# packaging step writes them ("<sha256>  <name>").
set -eu

version=${1:?usage: release-exporters.sh <version> [<dist folder>]}
dist=${2:-exporters/dist}
out=desktop/release
sums=$out/SHA256SUMS.txt
LC_ALL=C
export LC_ALL

if [ ! -f "$sums" ]; then
	echo "release-exporters: $sums is missing; run make release-build first" >&2
	exit 1
fi

for name in "shipcheck-godot-$version.zip"; do
	if [ ! -f "$dist/$name" ]; then
		echo "release-exporters: $dist/$name is missing; make -C exporters package writes it" >&2
		exit 1
	fi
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
