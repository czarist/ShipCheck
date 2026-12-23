extends Reference
## Colours of the UI exports as integers (docs/ui-contrast.md 2.7 and 4.2). The engine gives floats from 0 to
## 1; the first thing the seam does is `pack` them into four ints from 0 to 255 (red, green, blue, alpha), and
## from then on every step is integer arithmetic, so the same scene gives the same bytes on any machine.

const Check = preload("res://addons/shipcheck/core/check.gd")

const HEX = "^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?\\z"


## floor(n / 255) of a small non-negative int, exact: a float division of such ints never lands on the wrong
## side of an integer.
static func _div255(n: int) -> int:
	return int(floor(float(n) / 255.0))


## One channel of the engine, 0.0 to 1.0, as 0 to 255: the nearest integer, a half rounds up.
static func channel(value: float) -> int:
	return int(clamp(int(floor(value * 255.0 + 0.5)), 0, 255))


static func pack(red: float, green: float, blue: float, alpha: float) -> Array:
	return [channel(red), channel(green), channel(blue), channel(alpha)]


## x * y / 255 rounded to the nearest integer: how a tint (the `modulate` of a node) scales a channel.
static func scale(x: int, y: int) -> int:
	return _div255(x * y + 127)


## A colour times a tint, channel by channel (a tint of 255 everywhere changes nothing).
static func tint(colour: Array, by: Array) -> Array:
	return [scale(colour[0], by[0]), scale(colour[1], by[1]), scale(colour[2], by[2]), scale(colour[3], by[3])]


## `top` (with its alpha) composited over the opaque `base` (three channels), in the encoded sRGB values
## as the format says (4.2): c = floor((a * f + (255 - a) * b + 127) / 255).
static func over(top: Array, base: Array) -> Array:
	var a: int = top[3]
	var out := []
	for i in 3:
		out.append(_div255(a * top[i] + (255 - a) * base[i] + 127))
	return out


## `#rrggbb`, or `#rrggbbaa` when the alpha is below 255 (lower case: the writer's one spelling).
static func hex(colour: Array) -> String:
	var text := "#%02x%02x%02x" % [colour[0], colour[1], colour[2]]
	if colour[3] < 255:
		text += "%02x" % colour[3]
	return text


## The first three channels of a colour, [] for none. (`Array.slice(0, 3)` of Godot 3 keeps four: its end is
## inclusive, docs/exporters.md 12.2.)
static func rgb(colour: Array) -> Array:
	if colour.size() < 3:
		return []
	return [colour[0], colour[1], colour[2]]


## The four channels of a `#rrggbb` or `#rrggbbaa` text; [] when it is not one.
static func parse(text) -> Array:
	if typeof(text) != TYPE_STRING or not Check.matches(HEX, text):
		return []
	var out := []
	for i in 3:
		out.append(("0x" + text.substr(1 + 2 * i, 2)).hex_to_int())
	out.append(("0x" + text.substr(7, 2)).hex_to_int() if text.length() == 9 else 255)
	return out
