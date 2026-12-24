## The screens of the fixture. `say` and `choice` are the engine's required ones (a project with no `gui.rpy` has none), written here.
## `fx_menu`, `fx_hud` and `fx_stress` are the three exported by the plugin (settings in shipcheck_fixture.rpy). Every interactive
## element has an explicit size, so its box does not depend on the font.

screen say(who, what):
    window id "window":
        xalign 0.5
        yalign 1.0
        vbox:
            if who is not None:
                text who id "who"
            text what id "what"

screen choice(items):
    vbox:
        xalign 0.5
        yalign 0.4
        for item in items:
            textbutton item.caption action item.action

## The menu: one text fails the contrast, one button sits half outside the viewport, two buttons overlap, one is too small.
screen fx_menu():
    frame:
        background Solid("#202020")
        xpos 0
        ypos 0
        xysize (1280, 720)
        text "Starfall" color "#ffffff" size 48 xpos 100 ypos 40 id "title"
        text "Press Start to begin" color "#707070" size 20 xpos 100 ypos 120 id "hint"
        textbutton "Start" action Return() xpos 100 ypos 200 xysize (160, 40) id "start"
        textbutton "Load" action Return() xpos 100 ypos 300 xysize (160, 40) id "load"
        textbutton "Options" action Return() xpos 160 ypos 310 xysize (160, 40) id "options"
        textbutton "Quit" action Return() xpos 1240 ypos 20 xysize (80, 40) id "quit"
        textbutton "x" action Return() xpos 600 ypos 400 xysize (16, 16) id "mute"

## The HUD: a large text with too little contrast over a flat fill, and a caption over a Frame, whose colour the exporter cannot know.
screen fx_hud():
    frame:
        background Solid("#ffffff")
        xpos 20
        ypos 20
        xysize (300, 80)
        text "HP 40" color "#c0c0c0" size 28 id "hp"
    frame:
        background Frame(Solid("#303030"), 4, 4)
        xpos 20
        ypos 120
        xysize (300, 60)
        text "Low oxygen" color "#ffffff" size 22 id "caption"
