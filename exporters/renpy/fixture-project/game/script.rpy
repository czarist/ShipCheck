## The story: a few labels, one line spoken with a sound, a menu with two ways on. The sessions that the fixture records are driven by
## the testcases of tests.rpy; this script is what a distribution of the fixture packs.

define narrator_voice = Character(None)

default fixture_visited = 0

label start:
    scene black
    if fixture_quit:
        ## Only the level 5 runs of a built package set this: play the sound once, then end, so that a capture is finalised.
        $ renpy.music.play("audio/door.wav", channel="sound")
        $ renpy.pause(1.5, hard=True)
        $ renpy.quit()
    "Starfall station, 02:14. The airlock cycles."
    play sound "audio/door.wav"
    "The inner door opens. [fixture_visited] rooms visited."
    $ fixture_visited += 1
    menu:
        "Walk to the bridge":
            jump bridge
        "Check the engine room":
            jump engine

label bridge:
    "The bridge is dark. A timer blinks and nobody hears it."
    return

label engine:
    "The engine hums. A low alarm is the only warning."
    return
