#!/bin/sh
# Level 5 of docs/exporters.md 15.6 (E51), in the pinned image with no network: the package unpacked into a folder
# outside the repository, a clean game beside it, published (with the manifest target of the README), and the published
# game run with and without the opt-in. Called by run-tests.sh; tests/Unit/PackageTests5.cs then checks what it left.
#
#   level5.sh <zip> <packager dll> <new work folder> [fna]
# With `fna` (E52, in the FNA image) the clean game is the FNA one, with FNA's source beside the unpacked package.
set -eu

zip=${1:?usage: level5.sh <zip> <packager dll> <work folder>}
packager=${2:?}
work=${3:?}
framework=${4:-monogame}
repo=/repo/exporters
game_project=$repo/xna/tests/PackageGame/PackageGame.csproj
library=ShipCheck.MonoGame.csproj
references='<PackageReference Include="MonoGame.Framework.DesktopGL" Version="3.8.6.1" />'
if [ "$framework" = fna ]; then
  game_project=$repo/xna/tests/PackageGame/FNA/PackageGame.csproj
  library=ShipCheck.FNA.csproj
  references='<ProjectReference Include="../FNA/FNA.Core.csproj" />'
fi

rm -rf "$work"
mkdir -p "$work"
dotnet "$packager" unpack "$zip" "$work/unpacked"
mv "$work/unpacked/shipcheck" "$work/shipcheck"
mkdir -p "$work/game"
cp "$game_project" "$repo/xna/tests/PackageGame/Program.cs" "$work/game/"
if [ "$framework" = fna ]; then
  cp -a /opt/FNA "$work/FNA"
fi
# A strict game, as many are: these settings must not reach the exporter's own projects.
# (Package pruning is only for this run: the image does not hold the netstandard packages that net8.0 already contains.)
cat > "$work/Directory.Build.props" <<'XML'
<Project>
  <PropertyGroup>
    <Nullable>enable</Nullable>
    <TreatWarningsAsErrors>true</TreatWarningsAsErrors>
    <RestoreEnablePackagePruning>true</RestoreEnablePackagePruning>
  </PropertyGroup>
</Project>
XML

echo "-- publish the clean game (Release) with the manifest target"
cd "$work/game"
# Restored from the image's package folder alone (there is no network). Publishing twice must not fail on the manifest.
dotnet restore PackageGame.csproj --source /opt/nuget -p:NuGetAudit=false -v quiet
dotnet restore ../shipcheck/tool/ShipCheck.Manifest.csproj --source /opt/nuget -p:NuGetAudit=false -v quiet
for turn in first second; do
  dotnet publish PackageGame.csproj --no-restore -c Release -o "$work/published" -p:ShipCheckManifest=true -p:NuGetAudit=false -v quiet -nologo
  test -f "$work/published/shipcheck.manifest.json" || { echo "the $turn publish wrote no manifest" >&2; exit 1; }
done

if [ "$framework" = fna ]; then
  echo "-- FNA somewhere else: an error that names the property, then -p:ShipCheckFnaProject"
  mv "$work/FNA" "$work/elsewhere"
  dotnet restore ../shipcheck/ShipCheck.FNA.csproj -p:NuGetAudit=false -v quiet
  if dotnet build ../shipcheck/ShipCheck.FNA.csproj --no-restore -c Release -v quiet -nologo > "$work/no-fna.log" 2>&1; then
    echo "the library built without FNA" >&2
    exit 1
  fi
  grep -q "set the property ShipCheckFnaProject" "$work/no-fna.log" || { cat "$work/no-fna.log" >&2; exit 1; }
  dotnet restore ../shipcheck/ShipCheck.FNA.csproj -p:ShipCheckFnaProject="$work/elsewhere/FNA.Core.csproj" -p:NuGetAudit=false -v quiet
  dotnet build ../shipcheck/ShipCheck.FNA.csproj --no-restore -c Release -p:ShipCheckFnaProject="$work/elsewhere/FNA.Core.csproj" -v quiet -nologo
  mv "$work/elsewhere" "$work/FNA"
fi

echo "-- the README's C# snippet, compiled as written (Debug and Release, warnings as errors)"
mkdir -p "$work/snippet"
awk '/^```csharp/ { on = 1; next } /^```/ { on = 0 } on' "$work/shipcheck/README.md" > "$work/snippet/MyGame.cs"
test -s "$work/snippet/MyGame.cs" || { echo "the package README has no C# snippet" >&2; exit 1; }
# A game without nullable annotations, as the snippet is written; it has no entry point, so it is built as a library.
cat > "$work/snippet/Snippet.csproj" <<XML
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <CheckEolTargetFramework>false</CheckEolTargetFramework>
    <Nullable>disable</Nullable>
  </PropertyGroup>
  <ItemGroup>
    <ProjectReference Include="../shipcheck/$library" />
    $references
  </ItemGroup>
</Project>
XML
dotnet restore "$work/snippet/Snippet.csproj" --source /opt/nuget -p:NuGetAudit=false -v quiet
for configuration in Debug Release; do
  dotnet build "$work/snippet/Snippet.csproj" --no-restore -c "$configuration" -p:NuGetAudit=false -v quiet -nologo
done

echo "-- the tool where only a later runtime is installed (RollForward)"
later=$work/dotnet-later
mkdir -p "$later/shared/Microsoft.NETCore.App"
cp "$(readlink -f "$(command -v dotnet)")" "$later/dotnet"
ln -s /usr/share/dotnet/host "$later/host"
ln -s /usr/share/dotnet/shared/Microsoft.NETCore.App/11.* "$later/shared/Microsoft.NETCore.App/"
mkdir -p "$work/other"
echo library > "$work/other/Game.dll"
DOTNET_ROOT=$later "$later/dotnet" "$work/shipcheck/tool/bin/Release/net8.0/shipcheck-manifest.dll" --manifest-folder "$work/other"

# play <label> <opt-in>: the published game with the capture and UI switches, under Xvfb.
play() {
  mkdir -p "$work/data-$1"
  status=0
  SHIPCHECK_TEST_ALLOW=$2 SDL_AUDIODRIVER=dummy ALSOFT_DRIVERS=null XVFB_EXEC_LOG="$work/xvfb-$1.log" timeout -k 10 90 \
    sh "$repo/renpy/tools/xvfb-exec.sh" 320x180x24 dotnet "$work/published/PackageGame.dll" "$work/data-$1" --shipcheck-capture --shipcheck-ui \
    > "$work/$1.log" 2>&1 || status=$?
  if [ "$status" != 0 ]; then
    cat "$work/$1.log" "$work/xvfb-$1.log" >&2 || true
    echo "the published game ($1) ended with status $status" >&2
    exit 1
  fi
}

echo "-- the published game without the opt-in, then with it"
play blocked 0
play allowed 1
