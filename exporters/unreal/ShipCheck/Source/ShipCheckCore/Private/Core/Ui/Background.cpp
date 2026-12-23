#include "Core/Ui/Background.h"

namespace shipcheck {
namespace exporters {

namespace {

// The translucent layers (nearest first) composited, farthest first, over the opaque `base`.
Rgb Flatten(const std::vector<Rgba>& pending, Rgb base) {
  Rgb colour = base;
  for (std::size_t i = pending.size(); i > 0; i--) colour = Colour::Over(pending[i - 1], colour);
  return colour;
}

}  // namespace

Behind Background::Resolve(const std::vector<Layer>& layers, const std::optional<Rgb>& backdrop) {
  std::vector<Rgba> pending;
  Behind found;
  for (const Layer& layer : layers) {
    if (layer.state == Layer::None) continue;
    if (layer.state == Layer::Unknown) {
      found.reason = "unknown_layer";
      return found;
    }
    const Rgba& rgba = layer.rgba;
    if (rgba[3] == 0) continue;
    if (rgba[3] == 255) {
      found.ok = true;
      found.rgb = Flatten(pending, {rgba[0], rgba[1], rgba[2]});
      return found;
    }
    pending.push_back(rgba);
  }
  if (backdrop.has_value()) {
    found.ok = true;
    found.rgb = Flatten(pending, *backdrop);
    return found;
  }
  found.reason = "no_opaque_layer";
  return found;
}

}  // namespace exporters
}  // namespace shipcheck
