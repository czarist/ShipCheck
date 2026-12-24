"""Colours of the UI exports as integers (docs/ui-contrast.md 2.7 and 4.2). The engine gives four integers from 0 to 255 (red,
green, blue, alpha; a Ren'Py `Color` is such a tuple), and from then on every step is integer arithmetic, so the same screen
gives the same bytes on any machine. The twin of the Godot core's ui/colour.gd, which also packs engine floats (Ren'Py gives
integers, so there is no `pack`)."""

from .. import check

HEX = r"^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?\Z"


def scale(x, y):
    """x * y / 255 rounded to the nearest integer: how a tint scales a channel."""
    return (x * y + 127) // 255


def tint(colour, by):
    """A colour times a tint, channel by channel (a tint of 255 everywhere changes nothing)."""
    return [scale(colour[0], by[0]), scale(colour[1], by[1]), scale(colour[2], by[2]), scale(colour[3], by[3])]


def over(top, base):
    """`top` (with its alpha) composited over the opaque `base` (three channels), in the encoded sRGB values as the format
    says (4.2): c = floor((a * f + (255 - a) * b + 127) / 255)."""
    a = top[3]
    return [(a * top[i] + (255 - a) * base[i] + 127) // 255 for i in range(3)]


def to_hex(colour):
    """`#rrggbb`, or `#rrggbbaa` when the alpha is below 255 (lower case: the writer's one spelling)."""
    text = "#%02x%02x%02x" % (colour[0], colour[1], colour[2])
    if colour[3] < 255:
        text += "%02x" % colour[3]
    return text


def parse(text):
    """The four channels of a `#rrggbb` or `#rrggbbaa` text; [] when it is not one."""
    if type(text) is not str or not check.matches(HEX, text):
        return []
    out = [int(text[1 + 2 * i:3 + 2 * i], 16) for i in range(3)]
    out.append(int(text[7:9], 16) if len(text) == 9 else 255)
    return out


def valid_channels(colour):
    """Whether `colour` is four integers from 0 to 255 (what the seam hands over)."""
    if type(colour) not in (list, tuple) or len(colour) != 4:
        return False
    for channel in colour:
        if type(channel) is not int or channel < 0 or channel > 255:
            return False
    return True
