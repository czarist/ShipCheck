#!/bin/sh
# Runs inside the exporters-unity container (exporters/Makefile, targets `test` and `unit-unity`). The repository is
# mounted read-only under /repo; the Unity folder is copied into /tmp, where the build may write bin and obj.
#   1. the unit tests of the engine-free Core, compiled as netstandard2.1 and C# 9 (the Unity ceiling)
#   2. the same run with coverlet, and the 80% gate of DECISIONS.md #52 on lines, methods and classes (CoverageGate)
# Arguments: `unit` runs step 1 only; any other argument is passed to `dotnet test` (for example
# `--filter FullyQualifiedName~SinkTests`).
set -eu

mode=all
if [ "${1:-}" = "unit" ]; then
  mode=unit
  shift
fi

work=/tmp/work
rm -rf "$work" /tmp/results
mkdir -p "$work"
cp -R /repo/exporters/unity/. "$work"/
cd "$work/tests"

export HOME=/tmp/home
mkdir -p "$HOME"
export SHIPCHECK_REPO=/repo

# Restore comes from /opt/nuget, filled when the image was built: no network at run time.
dotnet restore Core.Tests/ShipCheck.Exporters.Core.Tests.csproj -v quiet
dotnet restore CoverageGate/CoverageGate.csproj -v quiet

echo "== unit tests (.NET SDK $(dotnet --version))"
if [ "$mode" = "unit" ]; then
  dotnet test Core.Tests/ShipCheck.Exporters.Core.Tests.csproj --no-restore -c Release -v minimal "$@"
  exit 0
fi

echo "== coverage of Packages/com.shipcheck.exporter/Core"
dotnet test Core.Tests/ShipCheck.Exporters.Core.Tests.csproj --no-restore -c Release -v minimal \
  --settings coverlet.runsettings --collect:"XPlat Code Coverage" --results-directory /tmp/results "$@"
report=$(find /tmp/results -name 'coverage.cobertura.xml' | head -n 1)
if [ -z "$report" ]; then
  echo "no coverage report was written" >&2
  exit 2
fi
dotnet run --project CoverageGate/CoverageGate.csproj --no-restore -c Release -- "$report"
