#!/bin/sh
# Runs inside the exporters-monogame container (exporters/Makefile, targets `test` and `test-monogame`). The repository
# is mounted read-only under /repo; xna/ and unity/ (the linked Core and its tests) are copied into /tmp, keeping their
# relative places, where the build may write bin and obj.
#   level 1  xunit on the real .NET 8.0 runtime, with coverlet and the 80% gate of DECISIONS.md #52 (the Unity CoverageGate)
#   level 2  compile the library, the tool, a DesktopGL game and, compile only, a WindowsDX game; then start the tool
#   level 3  the game of tests/SeamGame in MonoGame under Xvfb and the software renderer, on the 8.0 and the 11 runtime
#   level 4  the fixture game (tools/fixture.sh): its files are the bytes of the section 8.2 samples, its expectations marked
#   level 5  the package (the packager tools/Package, run here directly; tools/package.sh is the Makefile's): its content, then a clean game built from it (tools/level5.sh)
set -eu

work=/tmp/work
rm -rf "$work" /tmp/results /tmp/published
mkdir -p "$work/exporters"
cp -R /repo/exporters/xna /repo/exporters/unity "$work/exporters/"
cd "$work/exporters/xna"

export HOME=/tmp/home
mkdir -p "$HOME"
export SHIPCHECK_REPO=/repo
repo_xna=/repo/exporters/xna

# Restore comes from /opt/nuget, filled when the image was built, against the committed lock files: no network.
restore() {
  dotnet restore "$1" --locked-mode -p:NuGetAudit=false -v quiet
}

echo "== level 1: unit and conformance (.NET SDK $(dotnet --version), runtime 8.0)"
restore tests/Unit/ShipCheck.MonoGame.Tests.csproj
dotnet test tests/Unit/ShipCheck.MonoGame.Tests.csproj --no-restore -c Release -v minimal \
  --filter 'Level!=3&Level!=4&Level!=5' --settings tests/coverlet.runsettings --collect:"XPlat Code Coverage" --results-directory /tmp/results
report=$(find /tmp/results -name 'coverage.cobertura.xml' | head -n 1)
if [ -z "$report" ]; then
  echo "no coverage report was written" >&2
  exit 2
fi
# Without this a report that lost one of the two would pass on the other alone.
for assembly in ShipCheck.MonoGame shipcheck-manifest; do
  if ! grep -q "<package name=\"$assembly\"" "$report"; then
    echo "the coverage report does not measure $assembly" >&2
    exit 2
  fi
done
echo "== coverage of the library (linked Core and src/) and of the manifest tool"
dotnet run --project ../unity/tests/CoverageGate/CoverageGate.csproj -c Release -- "$report"

echo "== level 2: compile"
for project in ShipCheck.MonoGame.csproj tool/ShipCheck.Manifest.csproj tests/Game/DesktopGL/DesktopGL.csproj tests/Game/WindowsDX/WindowsDX.csproj tests/SeamGame/SeamGame.csproj; do
  echo "-- $project"
  restore "$project"
  # --no-incremental: level 1 built the library and the tool without -warnaserror, and an up-to-date build warns of nothing.
  dotnet build "$project" --no-restore --no-incremental -c Release -warnaserror -v quiet -nologo
done
# PrivateAssets="All": the library's platform package must not reach a game on another one.
if [ -n "$(find tests/Game/WindowsDX/bin -name '*SDL*')" ]; then
  echo "the DesktopGL package of the library reached the WindowsDX game" >&2
  exit 1
fi

echo "== the manifest tool as a program"
mkdir -p /tmp/published
echo library > /tmp/published/Game.dll
tool=tool/bin/Release/net8.0/shipcheck-manifest.dll
dotnet "$tool" --manifest-folder /tmp/published
test -f /tmp/published/shipcheck.manifest.json
code=0
dotnet "$tool" > /dev/null 2>&1 || code=$?
test "$code" -eq 2

echo "== level 3: the seam in the real framework (Xvfb, software renderer, dummy audio)"
SHIPCHECK_SEAM_GAME="$work/exporters/xna/tests/SeamGame/bin/Release/net8.0/SeamGame.dll" \
  dotnet test tests/Unit/ShipCheck.MonoGame.Tests.csproj --no-build -c Release -v minimal --filter 'Level=3'

echo "== level 4: the fixture game in MonoGame (tools/fixture.sh) and its files"
sh "$repo_xna/tools/fixture.sh" /tmp/fixture > /tmp/fixture.log 2>&1 || { cat /tmp/fixture.log >&2; exit 1; }
cat /tmp/fixture.log
SHIPCHECK_FIXTURE=/tmp/fixture SHIPCHECK_FIXTURE_NOTES=/tmp/fixture-work/sessions.txt \
  dotnet test tests/Unit/ShipCheck.MonoGame.Tests.csproj --no-build -c Release -v minimal --filter 'Level=4'

echo "== level 5: the package, and a clean game built from it"
# Built twice, into two folders: the same tree must give the same bytes.
for turn in pkg pkg-again; do
  mkdir -p "/tmp/$turn"
  dotnet build tools/Package/Package.csproj -c Release -p:NuGetAudit=false -warnaserror -v quiet -nologo
  dotnet tools/Package/bin/Release/net8.0/Package.dll pack /repo "/tmp/$turn"
done
zip=$(ls /tmp/pkg/shipcheck-monogame-*.zip)
if dotnet tools/Package/bin/Release/net8.0/Package.dll pack /repo /tmp/pkg-again 9.9.9.9; then
  echo "the packager accepted a version the Core does not carry" >&2
  exit 1
fi
sh "$repo_xna/tools/level5.sh" "$zip" "$PWD/tools/Package/bin/Release/net8.0/Package.dll" /tmp/level5
SHIPCHECK_PACKAGE="$zip" SHIPCHECK_PACKAGE_AGAIN="/tmp/pkg-again/$(basename "$zip")" SHIPCHECK_LEVEL5=/tmp/level5 \
  dotnet test tests/Unit/ShipCheck.MonoGame.Tests.csproj --no-build -c Release -v minimal --filter 'Level=5'
