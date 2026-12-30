## The screen of the level 4 UI scenario (docs/exporters.md 14.6, E29): flat fills and text only, no asset. `score` has a style
## colour over a flat fill, `start` is the inner Text of a textbutton, `state` shows a variable the export sets first, `tagged` has a
## colour tag (left out and counted), and `framed` sits on a Frame (not a flat fill, left out and counted). `scroller` is a viewport (E29, layout stress)
## of 200 by 60 holding three lines taller than it is: a clip, and an element that scrolls.

default l4_label = "idle"

screen l4_hud():
    text "edge" id "edge" xalign 1.0 yalign 1.0
    frame:
        background Solid("#202020")
        xalign 0.0
        yalign 0.0
        padding (10, 10)
        vbox:
            text "Score 100" color "#808080" size 24 id "score"
            textbutton "Start" action Return() id "start"
            add Solid("#ff0000", xysize=(50, 20))
            text "{color=#f00}red{/color} tail" id "tagged"
            text "[l4_label]" id "state"
            frame:
                background Frame(Solid("#303030"), 4, 4)
                text "framed" id "framed"
    viewport id "scroller":
        xpos 300
        ypos 400
        xysize (200, 60)
        vbox:
            text "line one" id "one"
            text "line two" id "two"
            text "line three" id "three"

## E59: declared screens that block the export (L4_SCREENS=blocked, stuck, left), each in front of a good one.
## `l4_newcontext` and `l4_menu` hold an interaction of their own open for ever (a new context): the engine still calls its periodic callbacks
## there, so the plugin can stop them. `l4_spin` never gives the main thread back: nothing can stop it, only the message can be written.
## `l4_jump` takes the game elsewhere.

init python:
    def l4_spin():
        while True:
            pass

screen l4_newcontext():
    text "a new context"
    timer 0.1 action Function(renpy.invoke_in_new_context, renpy.pause, hard=True)

screen l4_menu():
    text "the game menu"
    timer 0.1 action ShowMenu("l4_menu_page")

screen l4_menu_page():
    text "page"

screen l4_spin():
    text "spin"
    timer 0.1 action Function(l4_spin)

## A screen that catches what the plugin raises, one that blocks again while it unwinds (neither can be stopped), and one that starts a
## second interaction in the same context, which the engine refuses with an exception.
init python:
    def l4_swallow():
        while True:
            try:
                renpy.invoke_in_new_context(renpy.pause, hard=True)
            except:
                pass

    def l4_block_again():
        try:
            renpy.invoke_in_new_context(renpy.pause, hard=True)
        finally:
            renpy.invoke_in_new_context(renpy.pause, hard=True)

screen l4_except():
    text "except"
    timer 0.1 action Function(l4_swallow)

screen l4_finally():
    text "finally"
    timer 0.1 action Function(l4_block_again)

screen l4_nest():
    text "nest"
    timer 0.1 action Function(renpy.pause, hard=True)

## Game code that runs outside the screen's body: an `on "show"` and an `on "hide"` action.
screen l4_onshow():
    text "on show"
    on "show" action Function(renpy.invoke_in_new_context, renpy.pause, hard=True)

screen l4_onhide():
    text "on hide"
    on "hide" action Function(renpy.invoke_in_new_context, renpy.pause, hard=True)

screen l4_hidespin():
    text "on hide, a loop"
    on "hide" action Function(l4_spin)

screen l4_jump():
    text "jump"
    timer 0.1 action Jump("l4_elsewhere")
