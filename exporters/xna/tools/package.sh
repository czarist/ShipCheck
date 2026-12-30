#!/bin/sh
# `make -C exporters package-monogame` (E51): builds the packager (tools/Package) in the pinned image and writes
# /dist/shipcheck-monogame-<version>.zip from the read-only repository under /repo.
#
#   package.sh [version]
set -eu

work=/tmp/package-tool
rm -rf "$work"
mkdir -p "$work" /tmp/home
export HOME=/tmp/home
cp /repo/exporters/xna/tools/Package/Package.csproj /repo/exporters/xna/tools/Package/Program.cs "$work/"
dotnet build "$work/Package.csproj" -c Release -p:NuGetAudit=false -o "$work/bin" -v quiet -nologo
dotnet "$work/bin/Package.dll" pack /repo /dist ${1:+"$1"}
