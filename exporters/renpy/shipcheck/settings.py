"""The settings of the ShipCheck exporter (docs/exporters.md 14.4): a plain module, because `config` is locked after init and a name
that Ren'Py does not know cannot be added to it. The developer sets what they need in an `init python` block of their own,
before the plugin's first use:

    init python:
        import shipcheck.settings as shipcheck_settings
        shipcheck_settings.auto_start = True

Nothing here starts a capture by itself: a capture starts only by a call, the `shipcheck_capture` command, or `auto_start` in
developer mode (docs/exporters.md 14.5)."""

# Where files go: an absolute folder. Empty: in developer mode `<project>/shipcheck-out`; otherwise nothing is written.
out_dir = ""
# Starts a capture when the game starts, in developer mode only.
auto_start = False
# A capture in a build where `config.developer` is false (a built package) needs this, set explicitly.
release_capture = False
# The file stem (letters, digits, - and _), the `max_segments` cap, the labels written into the files.
session = ""
max_segments = 0
name = ""
build = ""
engine = ""
# Audio cues: the catalogue (`{"id", "role", "alternatives", ["directional"], ["windowMs"]}`, the role is mandatory and never
# defaulted), the visual ids, the table of sound file names to cue ids (exact) and of file name prefixes to cue ids, and the
# default window in milliseconds.
cues = []
visuals = []
files = {}
prefixes = {}
window_ms = 200
# Session stability: the counters (`{"id", "source"}` with source `memory_resident` or `object_count`, or `{"id", "kind", "unit",
# ["maxGrowthPerMinute"], ["callable"]}`); empty means the two built-in ones. The sampler's interval in milliseconds and the
# game's own warm-up.
counters = []
interval_ms = 1000
warmup_ms = None
# The most sound-file reports the audio thread may leave undrained.
queue_max = 4096
# The build manifest (`shipcheck_manifest --folder <dir>`, docs/exporters.md 14.2): the members of the builder's config but `root`
# (`build` labels, `rules`, `list`, `ignore`, `unexpected_report`, `references`, `signature`; core/build/builder.py).
manifest = {}
# The UI exports, contrast and layout stress (testcase `shipcheck_export_ui`, docs/exporters.md 14.6, EX-53): the screens to show, each
# `{"id", "screen", ["args"], ["kwargs"], ["set"], ["backdrop"]}` (`set` is the store variables to set first); `ui_marks` is the
# marks of `<screen id>/<widget id or path>` (contrast: `contrast`, `fg`, `bg`, `weight`; layout: `layout`, `interactive`, `scrolls`; both:
# `id`, `skip`, `decor`), the only way to give a colour the engine cannot (a text over an image); `ui_classes` extends the class tables
# (`{"Class": {"contrast": "text", "layout": "button"}}`); `ui_backdrop` is the colour behind every screen that declares none;
# `ui_safe_area` the insets of the layout's safe area (`{"left", "top", "right", "bottom"}`, pixels at the virtual size);
# `ui_strict` refuses the whole export on any omission. The layout is made at the game's virtual size only: for another size, set
# `config.screen_width` and `config.screen_height` at init and run the testcase again.
ui_screens = []
ui_marks = {}
ui_classes = {}
ui_backdrop = ""
ui_safe_area = {}
ui_strict = False
ui_stem = ""
# The most seconds (1 to 100) for showing and reading one declared screen of the UI export, and again for hiding it.
# Over it the screen is stopped when the engine allows it, the log names it (`exporter.screen_timeout`, `exporter.screen_stuck`) and the export fails.
ui_screen_timeout = 20
