extends "res://tests/case.gd"
## The direction helper (docs/audio-cues.md 2.7, docs/exporters.md 3.6): a whole-degree angle clockwise from the
## way the listener faces becomes the sector 1 to 8; 0 is no direction. The wrap is 8 to 1, at 337 and 338 degrees.

const Direction = preload("res://addons/shipcheck/core/capture/direction.gd")


func test_the_sector_edges_are_whole_degrees_and_the_front_is_minus_22_to_22() -> void:
	var edges := {-22: 1, 0: 1, 22: 1, 23: 2, 67: 2, 68: 3, 90: 3, 112: 3, 113: 4, 157: 4, 158: 5, 180: 5, 202: 5, 203: 6, 247: 6, 248: 7, 270: 7,
		292: 7, 293: 8, 315: 8, 337: 8, 338: 1, 359: 1, 360: 1}
	for degrees in edges:
		equal(Direction.sector(degrees), edges[degrees], "%d degrees" % degrees)


func test_the_wrap_goes_from_the_front_left_to_the_front_and_negative_or_large_angles_count_round() -> void:
	equal([Direction.sector(337), Direction.sector(338)], [8, 1], "the wrap 8 to 1")
	equal([Direction.sector(-23), Direction.sector(-22)], [8, 1], "the same edge from the left")
	equal([Direction.sector(-90), Direction.sector(90 + 720), Direction.sector(-270), Direction.sector(-720 - 180)], [7, 3, 3, 5], "turns of 360 degrees")


func test_every_sector_is_45_whole_degrees_wide() -> void:
	var widths := {}
	for degrees in 360:
		var sector := Direction.sector(degrees)
		widths[sector] = widths.get(sector, 0) + 1
	equal(widths, {1: 45, 2: 45, 3: 45, 4: 45, 5: 45, 6: 45, 7: 45, 8: 45}, "eight sectors of 45 degrees, none from 0 and none above 8")


func test_the_angle_is_clockwise_with_the_second_axis_down_like_godot_2d() -> void:
	# Facing up the screen (0, -1): a target to the right is clockwise, +90.
	equal(Direction.angle(0.0, -1.0, 1.0, 0.0), 90, "right")
	equal(Direction.angle(0.0, -1.0, 0.0, 1.0), 180, "behind")
	equal(Direction.angle(0.0, -1.0, -1.0, 0.0), -90, "left")
	equal(Direction.angle(0.0, -1.0, 1.0, -1.0), 45, "front right")
	equal(Direction.angle(0.0, -1.0, 0.0, -5.0), 0, "ahead, whatever the distance")
	equal(Direction.angle(1.0, 0.0, 0.0, 1.0), 90, "turned right, a target below is on the right side")


func test_the_sector_of_a_vector_rounds_the_angle_to_a_whole_degree_first() -> void:
	equal(Direction.from_vectors(0.0, -1.0, tan(deg_to_rad(22.4)), -1.0), 1, "22.4 degrees rounds to 22, the front")
	equal(Direction.from_vectors(0.0, -1.0, tan(deg_to_rad(22.6)), -1.0), 2, "22.6 rounds to 23, the front right")
	equal(Direction.from_vectors(0.0, -1.0, -tan(deg_to_rad(22.4)), -1.0), 1, "the same on the left")
	equal(Direction.from_vectors(0.0, -1.0, -tan(deg_to_rad(22.6)), -1.0), 8, "and past the wrap")
	var names := {}
	for item in [[0.0, -1.0], [1.0, -1.0], [1.0, 0.0], [1.0, 1.0], [0.0, 1.0], [-1.0, 1.0], [-1.0, 0.0], [-1.0, -1.0]]:
		names[Direction.from_vectors(0.0, -1.0, item[0], item[1])] = true
	equal(names.keys(), [1, 2, 3, 4, 5, 6, 7, 8], "the eight compass points give the eight sectors in clockwise order")


func test_no_direction_is_never_made_up() -> void:
	equal(Direction.from_vectors(0.0, -1.0, 0.0, 0.0), 0, "a sound at the listener")
	equal(Direction.from_vectors(0.0, 0.0, 1.0, 0.0), 0, "a listener facing nowhere")
	equal(Direction.from_vectors(0.0, -1.0, NAN, 1.0), 0, "not a number")
	equal(Direction.from_vectors(0.0, -1.0, INF, INF), 0, "not a number after the cross product")
	equal(Direction.angle(0.0, -1.0, 0.0, 0.0), Direction.NONE, "the angle says none")
