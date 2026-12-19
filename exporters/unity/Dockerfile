# Exporters lane (E8): the pinned .NET SDK image that builds and tests the engine-free Unity Core and applies the
# coverage gate (docs/exporters.md 6.2). Built once (testing doctrine item 4); nothing of it ships.
#
# SDK: the official Microsoft .NET SDK 11.0.101 (MIT) on Ubuntu 26.04 "resolute", pinned by tag and digest.
# NuGet: the test tools below are restored once here, into /opt/nuget, from the three project files only (the
# versions live in those files, one place); the test run has no network and restores from that folder. All of them
# are development-only and none is shipped (docs/exporters.md 6.2, EX-9):
#   Microsoft.NET.Test.Sdk, coverlet.collector (MIT), xunit and xunit.runner.visualstudio (Apache-2.0).

ARG DOTNET_SDK_IMAGE=mcr.microsoft.com/dotnet/sdk:11.0.101-resolute@sha256:2a660309f71c98a08ed4f643fa97af262918c1ceb692121c05b08ad9b5e36e01

FROM ${DOTNET_SDK_IMAGE}
ENV DOTNET_NOLOGO=1 \
    DOTNET_CLI_TELEMETRY_OPTOUT=1 \
    DOTNET_SKIP_FIRST_TIME_EXPERIENCE=1 \
    DOTNET_GENERATE_ASPNET_CERTIFICATE=false \
    DOTNET_CLI_USE_MSBUILD_SERVER=0 \
    MSBUILDDISABLENODEREUSE=1 \
    NUGET_PACKAGES=/opt/nuget \
    NUGET_XMLDOC_MODE=skip
WORKDIR /seed
COPY tests/Core/ShipCheck.Exporters.Core.csproj tests/Core/
COPY tests/Core.Tests/ShipCheck.Exporters.Core.Tests.csproj tests/Core.Tests/
COPY tests/CoverageGate/CoverageGate.csproj tests/CoverageGate/
RUN dotnet restore tests/Core.Tests/ShipCheck.Exporters.Core.Tests.csproj \
 && dotnet restore tests/CoverageGate/CoverageGate.csproj \
 && chmod -R a+rX /opt/nuget \
 && rm -rf /seed
# The tests run as an unprivileged user with HOME in a tmpfs (exporters/docker-compose.exporters.yml).
USER 1000:1000
WORKDIR /tmp
