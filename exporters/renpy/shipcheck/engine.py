"""The screen calls of the engine that the UI export needs (docs/exporters.md 14.6), behind one small class. It receives Ren'Py's
`renpy` and `config` objects as arguments and imports no engine module at load time, so a test hands it fakes and the real seam
hands it the engine's own. Every call here was run in the real engine (Ren'Py 8.6.2, E29): `renpy.show_screen`,
`renpy.hide_screen`, `renpy.get_screen`, `renpy.display.render.render(screen, w, h, 0.0, 0.0)` and `screen.widgets`."""


class Engine:
    def __init__(self, renpy, config):
        self._renpy = renpy
        self._config = config

    # The exceptions the engine itself raises to move the game (a quit, a jump, a call, a restart, the end of a replay). They derive
    # from `Exception`, so a broad `except Exception` swallows them: a `renpy.pause` that ends in one of them is the engine at work, not a bug
    # of the plugin (E32: a quit during the export was reported as `exporter.internal_error`, "QuitException").
    CONTROL = ("QuitException", "JumpException", "JumpOutException", "CallException", "FullRestartException", "UtterRestartException", "EndReplay")

    def is_control(self, failure):
        """Whether `failure` is one of the engine's own control-flow exceptions, which must go on to the engine."""
        game = getattr(self._renpy, "game", None)
        for name in self.CONTROL:
            kind = getattr(game, name, None)
            if isinstance(kind, type) and isinstance(failure, kind):
                return True
        return False

    def size(self):
        """The game's virtual size, `config.screen_width` by `config.screen_height`: the size the engine lays a screen out at
        whatever the window is (measured in E29: a resized window is only scaled and letterboxed)."""
        return int(self._config.screen_width), int(self._config.screen_height)

    def show(self, declared):
        """Sets the declared store variables, then shows the screen with its arguments."""
        store = self._renpy.store
        for name in declared.get("set", {}):
            setattr(store, name, declared["set"][name])
        self._renpy.show_screen(declared["screen"], *declared.get("args", []), **declared.get("kwargs", {}))

    def hide(self, declared, immediately=False):
        """`immediately` removes the screen without its `on "hide"`, so without running any code of the game."""
        self._renpy.hide_screen(declared["screen"], immediately=immediately)

    def capture(self, declared, width, height):
        """The render of the shown screen at `width` by `height`, with what the walk needs; None when no such screen is shown."""
        shown = self._renpy.get_screen(declared["screen"])
        if shown is None:
            return None
        module = self._renpy.display.render
        return {"root": module.render(shown, width, height, 0.0, 0.0), "render_type": module.Render, "widgets": dict(shown.widgets)}
