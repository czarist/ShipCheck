extends RefCounted
## The direction of a sound or a visual event as the eight sectors of docs/audio-cues.md 2.7, from a whole-degree
## angle (docs/exporters.md 3.6: integer arithmetic on a whole-degree angle). Sectors are numbered clockwise from
## the way the listener faces: 1 front, 2 front right, 3 right, 4 back right, 5 back, 6 back left, 7 left, 8 front
## left; 0 means no direction. Each sector is 45 whole degrees wide and the front one is -22 to 22 degrees, so a
## boundary never falls between two whole degrees: 22 is the front, 23 is the front right, 337 is the front left
## and 338 is the front. The sector after 8 is 1 (the wrap). The core takes plain numbers, never a node or a vector
## type, so the engine seam only has to measure an angle.

const SECTORS := 8
const TURN := 360
const WIDTH := 45
const HALF := 22
const NONE := -1000  # the `angle` of a target that has none


## The sector 1 to 8 of an angle in whole degrees, clockwise from the facing direction (any int, negative ones
## count anticlockwise).
static func sector(degrees: int) -> int:
	var turn := posmod(degrees, TURN)
	return (turn + HALF) % TURN / WIDTH + 1


## The angle, in whole degrees (half away from zero) and clockwise as seen from above, from the vector `facing`
## to the vector `target`. Both vectors are in a plane whose second axis points down the screen, as Godot's 2D does,
## so a target to the right of a facing of (0, -1) is +90. -1000 when an angle does not exist (a zero vector, or
## a value that is not a number): never a made-up direction.
static func angle(facing_x: float, facing_y: float, target_x: float, target_y: float) -> int:
	if (facing_x == 0.0 and facing_y == 0.0) or (target_x == 0.0 and target_y == 0.0):
		return NONE
	var radians := atan2(facing_x * target_y - facing_y * target_x, facing_x * target_x + facing_y * target_y)
	if is_nan(radians):
		return NONE
	return roundi(rad_to_deg(radians))


## The sector of `target` seen from a listener that faces `facing` (see `angle`), 0 when there is no angle:
## a sound exactly at the listener has no direction, and a directional cue logged with 0 is refused by the
## capture, not given a sector.
static func from_vectors(facing_x: float, facing_y: float, target_x: float, target_y: float) -> int:
	var degrees := angle(facing_x, facing_y, target_x, target_y)
	return 0 if degrees == NONE else sector(degrees)
