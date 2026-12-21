using System;
using System.Collections.Generic;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// The one implementation of <see cref="IRecorderBackend"/>: the settings asset's capture JSON under the start
    /// options, the problems of every call as English texts that start with their stable code (docs/exporters.md 3,
    /// EX-8), and the log lines. No engine type: the log is a delegate (Unity: Debug.Log).
    /// </summary>
    public sealed class RecorderBackend : IRecorderBackend
    {
        private readonly Recorder _recorder;
        private readonly string _settings;
        private readonly Action<string> _log;

        public RecorderBackend(IHost host, string captureJson, bool allowRelease, Action<string> log)
        {
            _recorder = new Recorder(host, allowRelease);
            _settings = captureJson ?? "";
            _log = log;
        }

        public Recorder Recorder { get { return _recorder; } }

        public bool Running { get { return _recorder.Started && _recorder.Running; } }

        /// <summary>The text of a problem or a counted note: its stable code, a colon, its English text.</summary>
        public static string Line(Obj problem)
        {
            return Text.Str(problem["code"]) + ": " + Messages.Text(problem);
        }

        private string[] Say(IList<Obj> problems)
        {
            var lines = new string[problems.Count];
            for (var i = 0; i < lines.Length; i++)
            {
                lines[i] = Line(problems[i]);
                _log("shipcheck: " + lines[i]);
            }
            return lines;
        }

        public string[] Start(string optionsJson)
        {
            var problems = new List<Obj>();
            Obj options;
            if (!SeamConfig.Read(optionsJson, "options", out options, problems)) return Say(problems);
            return Start(options);
        }

        /// <summary>Starts with `options` laid over the capture settings of the asset (an option beats the asset).</summary>
        public string[] Start(Obj options)
        {
            var problems = new List<Obj>();
            Obj settings;
            if (!SeamConfig.Read(_settings, "captureJson", out settings, problems)) return Say(problems);
            problems = _recorder.Start(SeamConfig.Merge(settings, options));
            if (problems.Count == 0) _log("shipcheck: capture started");
            return Say(problems);
        }

        /// <summary>The start of a session asked by the command-line switch or the autostart setting: the switch's own members laid over the settings.</summary>
        public string[] Start(SwitchArgs args)
        {
            var options = new Obj();
            if (args.Folder != "") options["folder"] = args.Folder;
            if (args.Stem != "") options["stem"] = args.Stem;
            if (args.MaxSegments > 0) options["max_segments"] = (long)args.MaxSegments;
            if (args.Kinds.Count > 0) options["kinds"] = new List<object>(args.Kinds);
            return Start(options);
        }

        public string[] Stop()
        {
            if (!_recorder.Started) return new string[0];
            return Finish();
        }

        /// <summary>One frame of the engine: runs the captures and, when none writes any more (the segment cap, a failed write), ends them and says what was written.</summary>
        public void Tick(double deltaSeconds)
        {
            if (_recorder.Started && !_recorder.Frame(deltaSeconds)) Finish();
        }

        private string[] Finish()
        {
            var summary = _recorder.Stop();
            foreach (var path in summary.Files) _log("shipcheck: wrote " + System.IO.Path.GetFileName(path));
            _log("shipcheck: " + Text.Str(summary.Files.Count) + " file(s) written, " + Text.Str(summary.Ignored) + " row(s) ignored");
            return Say(summary.Notes);
        }

        public bool Cue(string id, int direction) { return _recorder.Cue(id, direction); }

        public bool Visual(string id, int direction) { return _recorder.Visual(id, direction); }

        public void Counter(string id, long value) { _recorder.Counter(id, value); }

        public bool InputValue(string device, string control, double value) { return _recorder.InputValue(device, control, value); }

        public bool RecordApplied(string device, string control, double value) { return _recorder.RecordApplied(device, control, value); }

        public bool MarkScene(string path) { return _recorder.MarkScene(path); }
    }
}
