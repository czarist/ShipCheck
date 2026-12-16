#!/bin/sh
# Entry of the pkg-test service (docker-compose.package.yml): runs under Xvfb, as a normal user.
#   smoke-entry.sh check
#   smoke-entry.sh smoke unpacked|appimage|deb
set -eu
mode="${1:-}"
[ "$#" -gt 0 ] && shift
mkdir -p "$HOME"
case "$mode" in
  check) exec node /packaging/check.mjs ;;
  smoke)
    kind="${1:-unpacked}"
    version=$(node -e 'console.log(JSON.parse(require("fs").readFileSync("/build-info.json","utf8")).version)')
    case "$kind" in
      unpacked) exe=/release/linux-unpacked/shipcheck; extra="" ;;
      appimage) exe="/release/ShipCheck-${version}-linux-x64.AppImage"; extra="--appimage" ;;
      deb)
        rm -rf /tmp/deb && mkdir -p /tmp/deb
        dpkg-deb -x "/release/ShipCheck-${version}-linux-x64.deb" /tmp/deb
        exe=/tmp/deb/opt/ShipCheck/shipcheck; extra="--read-only /tmp/deb" ;;
      *) echo "smoke kind: unpacked|appimage|deb" >&2; exit 64 ;;
    esac
    # shellcheck disable=SC2086
    exec xvfb-run -a --server-args="-screen 0 1280x1024x24 -nolisten tcp" node /packaging/smoke.mjs "$kind" "$exe" $extra ;;
  *) echo "usage: smoke-entry.sh check|smoke <kind>" >&2; exit 64 ;;
esac
