extends RefCounted
## The engine-free entry of the core (docs/exporters.md 4.1): model -> validator -> canonical writer ->
## file sink. A model that fails is never written; nothing is written whole that breaks a limit.
## Results are {"ok", "bytes" or "path", "problems"}; a problem is {"code", ...its parameters}.

const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Sink = preload("res://addons/shipcheck/core/sink.gd")
const Version = preload("res://addons/shipcheck/core/version.gd")


## The one top-level `x-exporter` label an exporter may write (docs/exporters.md 3): `shipcheck-godot <VERSION>`.
static func signature() -> String:
	return "shipcheck-godot " + Version.VERSION


## The bytes of `model` in the format `id`, or the problems that stop it.
static func encode(id: String, model) -> Dictionary:
	var format = Formats.script(id)
	if format == null:
		return {"ok": false, "bytes": PackedByteArray(), "problems": [{"code": "exporter.format_unknown", "format": id}]}
	var problems: Array[Dictionary] = format.validate(model)
	if not problems.is_empty():
		return {"ok": false, "bytes": PackedByteArray(), "problems": problems}
	var data: PackedByteArray = format.write(model)
	if data.size() > Sink.MAX_BYTES:
		problems.append({"code": Problems.CODE, "problem": "too_large", "pointer": ""})
		return {"ok": false, "bytes": PackedByteArray(), "problems": problems}
	return {"ok": true, "bytes": data, "problems": problems}


## Encodes `model` and writes it into `folder` (absolute): the manifest as `shipcheck.manifest.json`,
## every other format as the next free `<stem>-<nnn><suffix>`.
static func write(id: String, model, folder: String, stem: String = "") -> Dictionary:
	var encoded := encode(id, model)
	if not encoded["ok"]:
		return {"ok": false, "path": "", "problems": encoded["problems"]}
	if id == "manifest":
		return Sink.write_fixed(folder, Formats.Manifest.NAME, encoded["bytes"])
	return Sink.write_series(folder, stem, Formats.suffix(id), encoded["bytes"])
