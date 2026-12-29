## The testcases of level 4 (the engine's own test facility, run by `renpy.sh <project> test <name>`). `test` starts the game at `label start`,
## which jumps to the scenario of L4_SCENARIO, so a testcase only waits for it. A `run Jump(...)` here entered the scenario a second time,
## in every run (E46).

testcase l4_audio:
    assert eval l4_done timeout 60

testcase l4_reload:
    assert eval l4_done timeout 60
