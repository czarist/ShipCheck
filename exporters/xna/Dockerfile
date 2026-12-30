# Exporters lane (E49): the pinned image that builds and tests the MonoGame exporter (docs/exporters.md 15). Built once
# (testing doctrine item 4); nothing of it ships.
#
# SDK: the official Microsoft .NET SDK 11.0.101 (MIT), the image of unity/Dockerfile. Runtime 8.0.34: copied from the
# official runtime image (DECISIONS.md #60: the library's floor, past end of support). Both pinned by digest.
# Level 3 runs a game under Xvfb with the Mesa software renderer (MIT, X11 and others), packages of the image's Ubuntu.
# NuGet: restored once here into /opt/nuget, against the committed lock files; the test run has no network. All of it is
# development-only and none is shipped: MonoGame.Framework.DesktopGL and WindowsDX (Ms-PL) with their native packages,
# among them OpenAL Soft (LGPL, approved in the test image only), NVorbis and SharpDX 4.2.0 (MIT; docs/exporters.md 15.8),
# Microsoft.NET.Test.Sdk and coverlet.collector (MIT), xunit and xunit.runner.visualstudio (Apache-2.0). What net8.0
# already holds is not restored (xna/Directory.Build.props).

ARG DOTNET_SDK_IMAGE=mcr.microsoft.com/dotnet/sdk:11.0.101-resolute@sha256:2a660309f71c98a08ed4f643fa97af262918c1ceb692121c05b08ad9b5e36e01
ARG DOTNET_RUNTIME_IMAGE=mcr.microsoft.com/dotnet/runtime:8.0@sha256:21b0f8ba67bef2f121781d17a8e21956aeaa2d8da8e4b5db0da1ea8f91e2b6a1

FROM ${DOTNET_RUNTIME_IMAGE} AS runtime8

FROM ${DOTNET_SDK_IMAGE}
COPY --from=runtime8 /usr/share/dotnet/shared/Microsoft.NETCore.App /usr/share/dotnet/shared/Microsoft.NETCore.App
# Level 3: a virtual X server and the software OpenGL renderer (Mesa llvmpipe).
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      xvfb xauth libgl1 libgl1-mesa-dri libx11-6 libxext6 libxrandr2 libxcursor1 libxi6 libxss1 libxtst6 \
 && rm -rf /var/lib/apt/lists/*
ENV DOTNET_NOLOGO=1 \
    DOTNET_CLI_TELEMETRY_OPTOUT=1 \
    DOTNET_SKIP_FIRST_TIME_EXPERIENCE=1 \
    DOTNET_GENERATE_ASPNET_CERTIFICATE=false \
    DOTNET_CLI_USE_MSBUILD_SERVER=0 \
    MSBUILDDISABLENODEREUSE=1 \
    NUGET_PACKAGES=/opt/nuget \
    NUGET_XMLDOC_MODE=skip
WORKDIR /seed
# The projects and their lock files only need to be there for a restore; unity/ is not needed.
COPY . xna/
RUN dotnet restore xna/tests/Unit/ShipCheck.MonoGame.Tests.csproj --locked-mode -p:NuGetAudit=false \
 && dotnet restore xna/tests/Game/DesktopGL/DesktopGL.csproj --locked-mode -p:NuGetAudit=false \
 && dotnet restore xna/tests/Game/WindowsDX/WindowsDX.csproj --locked-mode -p:NuGetAudit=false \
 && dotnet restore xna/tests/SeamGame/SeamGame.csproj --locked-mode -p:NuGetAudit=false \
 && chmod -R a+rX /opt/nuget \
 && rm -rf /seed
# The tests run as an unprivileged user with HOME in a tmpfs (exporters/docker-compose.exporters.yml).
USER 1000:1000
WORKDIR /tmp
