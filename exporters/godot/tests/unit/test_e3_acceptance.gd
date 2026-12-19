extends "res://tests/case.gd"
## E3 acceptance (AGENTS.md row E3, docs/exporters.md 3.1, 4.2, 11), in given/when/then form. The details of the
## builder are in test_manifest_build.gd and test_build_pattern.gd. Here: the sample, the export hook of a
## real headless `--export-pack`, the command, and the files that must stay in step.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")
const Fixture = preload("res://tests/support/build_fixture.gd")
const Manifest = preload("res://addons/shipcheck/core/formats/manifest.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Version = preload("res://addons/shipcheck/core/version.gd")

const SETTINGS_ON := """config_version=5

[application]

config/name="Fixture Game"
config/version="1.2.3"
config/features=PackedStringArray("4.8")

[editor_plugins]

enabled=PackedStringArray("res://addons/shipcheck/plugin.cfg")

[shipcheck]

manifest/write_on_export=true
manifest/rules=[{"match": "*.pck", "group": "data", "critical": true}]
manifest/ignore=["Logs"]
manifest/references=[{"match": "game.pck", "paths": ["readme.txt"]}]
"""

const PRESETS := """[preset.0]

name="Linux"
platform="Linux"
runnable=true
advanced_options=false
dedicated_server=false
custom_features=""
export_filter="all_resources"
include_filter=""
exclude_filter=""
export_path=""
encryption_include_filters=""
encryption_exclude_filters=""
seed=0
encrypt_pck=false
encrypt_directory=false

[preset.0.options]

binary_format/embed_pck=false
"""


## A copy of the plugin in a project of its own (`settings` is the project.godot), as a developer installs it.
func _project(name: String, settings: String) -> String:
	var project := scratch(name)
	OS.execute("cp", ["-R", REPO.path_join("exporters/godot/addons"), project.path_join("addons")])
	Fixture.put(project, "project.godot", settings)
	Fixture.put(project, "export_presets.cfg", PRESETS)
	return project


func _export(project: String, out: String) -> Dictionary:
	var output := []
	var code := OS.execute(OS.get_executable_path(), ["--headless", "--path", project, "--export-pack", "Linux", out], output, true)
	return {"code": code, "output": "\n".join(output)}


func test_given_a_headless_pack_export_when_the_hook_is_on_then_the_manifest_hashes_the_final_pack() -> void:
	# Given: a project with the plugin and the hook on, and a folder that already holds a readme and a log.
	var project := _project("e3-hook-project", SETTINGS_ON)
	var out := scratch("e3-hook-out")
	Fixture.put(out, "readme.txt", "read me\n")
	Fixture.put(out, "Logs/run.log", "log\n")
	# When: the real Godot exports a pack there.
	var run := _export(project, out.path_join("game.pck"))
	# Then: the export succeeded, and the manifest in the folder lists the pack with the hash of its final bytes.
	equal(run["code"], 0, "the export ends well: " + run["output"].right(600))
	check(run["output"].contains("shipcheck: manifest written to " + out.path_join("shipcheck.manifest.json")), "the hook said so: " + run["output"].right(600))
	var manifest: Dictionary = Model.from_json(read_text(out.path_join("shipcheck.manifest.json")))["value"]
	equal(Manifest.validate(manifest), [], "the E1 validator accepts it")
	var files := {}
	for file in manifest["files"]:
		files[file["path"]] = file
	equal(files.keys(), ["game.pck", "readme.txt"], "the pack and the readme; the log folder is ignored")
	equal(files["game.pck"]["sha256"], Fixture.sha256sum(out.path_join("game.pck")), "the hash of the final pack")
	equal(files["game.pck"]["size"], read_bytes(out.path_join("game.pck")).size(), "its size")
	check(files["game.pck"]["critical"] and files["game.pck"]["group"] == "data", "the rules of the settings")
	equal(files["game.pck"]["references"], ["readme.txt"], "the reference of the settings, found in the build folder")
	equal(manifest["build"], {"name": "Fixture Game", "version": "1.2.3", "platform": "linux-x64"}, "name and version of the project, platform of the export")
	equal(manifest["unexpected"], {"report": false, "ignore": ["Logs"]}, "unexpected.report stays off")
	equal(manifest["x-exporter"], "shipcheck-godot " + Version.VERSION, "the signature")
	# And: a second export into the same folder does not overwrite the manifest, and does not fail the export.
	var before := read_bytes(out.path_join("shipcheck.manifest.json"))
	var again := _export(project, out.path_join("game.pck"))
	equal(again["code"], 0, "the second export ends well")
	check(again["output"].contains("exporter.file_exists"), "and says the manifest exists")
	equal(read_bytes(out.path_join("shipcheck.manifest.json")), before, "the manifest is untouched")


func test_given_the_hook_is_off_when_a_pack_is_exported_then_no_manifest_is_written() -> void:
	var project := _project("e3-hook-off", SETTINGS_ON.replace("write_on_export=true", "write_on_export=false"))
	var out := scratch("e3-hook-off-out")
	var run := _export(project, out.path_join("game.pck"))
	equal(run["code"], 0, "the export ends well")
	equal(Array(DirAccess.get_files_at(out)), ["game.pck"], "only the pack")


func test_given_a_wrong_setting_when_the_hook_runs_then_the_export_still_ends_and_says_why() -> void:
	var project := _project("e3-hook-bad", SETTINGS_ON.replace("\"match\": \"*.pck\"", "\"match\": \"../x\""))
	var out := scratch("e3-hook-bad-out")
	var run := _export(project, out.path_join("game.pck"))
	equal(run["code"], 0, "the export ends well")
	check(run["output"].contains("exporter.config_invalid"), "the code is said: " + run["output"].right(400))
	equal(Array(DirAccess.get_files_at(out)), ["game.pck"], "no manifest")


func test_given_the_command_when_run_on_a_build_folder_then_the_manifest_is_written_and_the_exit_code_says_what_happened() -> void:
	# Given: a build folder. When: the command runs on a pristine copy of the project. Then: exit 0 and the manifest.
	var build := scratch("e3-command-build")
	Fixture.starfall(build)
	var script := "res://addons/shipcheck/editor/write_manifest.gd"
	var run := child(script, ["--manifest-folder=" + build], "e3-command-project")
	equal(run["code"], 0, "exit 0: " + run["output"].right(400))
	check(run["output"].contains("shipcheck: manifest written to " + build.path_join("shipcheck.manifest.json")), "the log says where")
	var manifest: Dictionary = Model.from_json(read_text(build.path_join("shipcheck.manifest.json")))["value"]
	equal(manifest["files"].size(), 8, "no rule and no ignore list: every file, the log too")
	equal(manifest["files"][0]["path"], "Starfall.exe", "sorted")
	# Then: a second run is refused, exit 1, nothing changed.
	var before := read_bytes(build.path_join("shipcheck.manifest.json"))
	var second := child(script, ["--manifest-folder=" + build], "e3-command-project-2")
	equal(second["code"], 1, "exit 1 when the manifest exists")
	check(second["output"].contains("exporter.file_exists"), "with its code")
	equal(read_bytes(build.path_join("shipcheck.manifest.json")), before, "untouched")
	# Then: a folder that is missing is refused with exit 1, a wrong argument with exit 2.
	equal(child(script, ["--manifest-folder=/tmp/shipcheck-tests/none"], "e3-command-project-3")["code"], 1, "a missing folder")
	var wrong := child(script, ["--folder=x"], "e3-command-project-4")
	equal(wrong["code"], 2, "a wrong argument")
	check(wrong["output"].contains("exporter.switch_invalid"), "with its code")
	equal(child(script, [], "e3-command-project-5")["code"], 2, "no argument")


func test_given_the_plugin_files_when_the_version_is_set_then_plugin_cfg_follows_the_core() -> void:
	var cfg := ConfigFile.new()
	equal(cfg.load("res://addons/shipcheck/plugin.cfg"), OK, "plugin.cfg loads")
	equal(cfg.get_value("plugin", "version"), Version.VERSION, "make version writes plugin.cfg too")
	equal(cfg.get_value("plugin", "script"), "editor/plugin.gd", "the plugin script")
	check(FileAccess.file_exists("res://addons/shipcheck/editor/plugin.gd"), "which exists")


func test_given_a_mixed_build_when_the_manifest_is_built_twice_then_the_second_is_the_first() -> void:
	# The run is repeatable on the very same folder (the first manifest is moved away, not overwritten).
	var build := scratch("e3-twice")
	Fixture.starfall(build)
	var config := Fixture.starfall_config(build)
	var first := Builder.write(config)
	var bytes := read_bytes(first["path"])
	DirAccess.rename_absolute(first["path"], "/tmp/shipcheck-tests/e3-twice-first.json")
	var second := Builder.write(config)
	equal(read_bytes(second["path"]), bytes, "the same bytes")


func test_given_the_messages_when_every_new_code_is_shown_then_it_has_an_english_text_with_its_parameters() -> void:
	var shown := Messages.text({"code": "exporter.reference_missing", "file": "a", "target": "b", "count": 2})
	equal(shown, "exporter.reference_missing: \"a\" declares the reference \"b\", which is not in the build folder (2 such references); nothing was written.", "a refusal")
	check(Messages.text({"code": "exporter.limit_files", "limit": 100000}).contains("more than 100000 files"), "the limit")
