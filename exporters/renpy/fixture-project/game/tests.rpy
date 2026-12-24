## The testcases of the fixture (the engine's own test facility, `renpy.sh <project> test <name>`): the scripted sessions of
## shipcheck_fixture.rpy. The UI export is the plugin's own testcase, `shipcheck_export_ui`.

testcase fixture_sessions:
    run Jump("fixture_sessions")
    assert eval fixture_done timeout 300
