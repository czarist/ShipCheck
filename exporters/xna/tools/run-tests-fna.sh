#!/bin/sh
# Runs inside the exporters-fna container (exporters/Makefile, targets `test` and `test-fna`), E52: the FNA side of the
# XNA exporter, the same sources as MonoGame's compiled against FNA 26.12 (docs/exporters.md 15). Levels 1 and the
# coverage gate are run-tests.sh's: the only source that differs is behind SHIPCHECK_FNA, in the glue and the signature.
#   level 2  compile FNA itself, then the library, the tool, a strict game and the seam game, warnings as errors
#   level 3  the game of tests/SeamGame in FNA under Xvfb and the software renderer, on the 8.0 and the 11 runtime
#   level 4  the fixture game (tools/fixture.sh ... fna): the MonoGame data but for the draw calls FNA does not count
#   level 5  the same package, its content, then a clean FNA game built from it (tools/level5.sh ... fna)
set -eu

work=/tmp/work
rm -rf "$work" /tmp/fixture /tmp/level5
mkdir -p "$work/exporters"
cp -R /repo/exporters/xna /repo/exporters/unity "$work/exporters/"
cp -a /opt/FNA "$work/exporters/FNA"
cd "$work/exporters/xna"

export HOME=/tmp/home
mkdir -p "$HOME"
export SHIPCHECK_REPO=/repo
repo_xna=/repo/exporters/xna
tests=tests/Unit/ShipCheck.MonoGame.Tests.csproj
game=tests/SeamGame/FNA/SeamGame.csproj

# FNA has no packages; the test project's come from /opt/nuget, filled when the image was built: no network.
restore() {
  dotnet restore "$1" -p:ShipCheckFramework=FNA --locked-mode -p:NuGetAudit=false -v quiet
}

echo "== level 2: compile (.NET SDK $(dotnet --version), FNA 26.12)"
# FNA's own warnings are its own: it is built first and left out of the -warnaserror builds below.
dotnet restore ../FNA/FNA.Core.csproj -p:NuGetAudit=false -v quiet
dotnet build ../FNA/FNA.Core.csproj --no-restore -c Release -v quiet -nologo -clp:ErrorsOnly
for project in ShipCheck.FNA.csproj tool/ShipCheck.Manifest.csproj tests/Game/FNA/FnaGame.csproj "$game"; do
  echo "-- $project"
  restore "$project"
  dotnet build "$project" --no-restore --no-incremental -c Release -p:BuildProjectReferences=false -warnaserror -v quiet -nologo
done
if [ -n "$(find tests/SeamGame/FNA/bin -name '*MonoGame*')" ]; then
  echo "MonoGame reached the FNA game" >&2
  exit 1
fi
# The seam game again, with its references, so that the library and FNA are copied beside it.
dotnet build "$game" --no-restore -c Release -v quiet -nologo
test -f tests/SeamGame/FNA/bin/Release/net8.0/ShipCheck.FNA.dll
restore "$tests"
dotnet build "$tests" --no-restore -c Release -p:ShipCheckFramework=FNA -v quiet -nologo

# The same test sources as MonoGame's, built with SHIPCHECK_FNA.
run_level() {
  dotnet test "$tests" --no-build -c Release -p:ShipCheckFramework=FNA -v minimal --filter "Level=$1"
}

echo "== level 3: the seam in FNA (Xvfb, software renderer, dummy audio)"
SHIPCHECK_SEAM_GAME="$work/exporters/xna/tests/SeamGame/FNA/bin/Release/net8.0/SeamGame.dll" run_level 3

echo "== level 4: the fixture game in FNA (tools/fixture.sh) and its files"
sh "$repo_xna/tools/fixture.sh" /tmp/fixture fna > /tmp/fixture.log 2>&1 || { cat /tmp/fixture.log >&2; exit 1; }
cat /tmp/fixture.log
SHIPCHECK_FIXTURE=/tmp/fixture SHIPCHECK_FIXTURE_NOTES=/tmp/fixture-work/sessions.txt run_level 4

echo "== level 5: the package, and a clean FNA game built from it"
for turn in pkg pkg-again; do
  mkdir -p "/tmp/$turn"
  dotnet build tools/Package/Package.csproj -c Release -p:NuGetAudit=false -warnaserror -v quiet -nologo
  dotnet tools/Package/bin/Release/net8.0/Package.dll pack /repo "/tmp/$turn"
done
zip=$(ls /tmp/pkg/shipcheck-monogame-*.zip)
sh "$repo_xna/tools/level5.sh" "$zip" "$PWD/tools/Package/bin/Release/net8.0/Package.dll" /tmp/level5 fna
SHIPCHECK_PACKAGE="$zip" SHIPCHECK_PACKAGE_AGAIN="/tmp/pkg-again/$(basename "$zip")" SHIPCHECK_LEVEL5=/tmp/level5 run_level 5
