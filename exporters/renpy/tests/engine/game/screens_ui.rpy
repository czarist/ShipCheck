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
