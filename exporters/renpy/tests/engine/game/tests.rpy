## The testcases of level 4 (the engine's own test facility, run by `renpy.sh <project> test <name>`).

testcase l4_audio:
    run Jump("l4_audio")
    assert eval l4_done timeout 60

testcase l4_reload:
    run Jump("l4_reload")
    assert eval l4_done timeout 60
