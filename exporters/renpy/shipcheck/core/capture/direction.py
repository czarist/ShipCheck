"""The direction of a sound as the eight sectors of docs/audio-cues.md 2.7, from a whole-degree angle (docs/exporters.md 3.6):
integer arithmetic only. Sectors are numbered clockwise from the way the listener faces: 1 front, 2 front right, 3 right,
4 back right, 5 back, 6 back left, 7 left, 8 front left; 0 means no direction. Each sector is 45 whole degrees wide and the
front one is -22 to 22 degrees, so a boundary never falls between two whole degrees: 22 is the front, 23 is the front right,
337 is the front left and 338 is the front. Ren'Py has no 2D or 3D position of a sound (docs/exporters.md 14.5), so the game
measures an angle itself and gives it to `sector`; the exporter never invents one."""

SECTORS = 8
TURN = 360
WIDTH = 45
HALF = 22


def sector(degrees):
    """The sector 1 to 8 of an angle in whole degrees, clockwise from the facing direction (any int, negative ones count
    anticlockwise; Python's `%` floors, so they need no special case). A bool or anything else that is not an int is 0."""
    if type(degrees) is not int:
        return 0
    return ((degrees % TURN) + HALF) % TURN // WIDTH + 1
