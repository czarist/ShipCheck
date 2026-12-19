using System.Collections.Generic;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>The user arguments of the command line, read by Guard.ParseSwitch.</summary>
    public sealed class SwitchArgs
    {
        public bool Requested;
        public string Folder = "";
        public string Stem = "";
        public int MaxSegments;
        public List<string> Kinds = new List<string>();
        public List<Obj> Problems = new List<Obj>();
    }

    /// <summary>
    /// The opt-in rules of a runtime capture (docs/exporters.md 4.3 and 9, EX-13): nothing starts unless it is asked
    /// for, and a release build asks twice. Decide is the one place that answers; the runtime script passes it whether
    /// the build is a development build, and the settings. ParseSwitch reads the command-line switch.
    /// </summary>
    public static class Guard
    {
        public const string Switch = "--shipcheck-capture";
        public const string Out = "--shipcheck-out=";
        public const string SessionArg = "--shipcheck-session=";
        public const string Segments = "--shipcheck-max-segments=";
        public const string Kinds = "--shipcheck-kinds=";

        /// <summary>The captures a session may run: the performance capture, the session stability series, the input sequence, the audio cue log.</summary>
        public static readonly string[] KindNames = { "performance", "stability", "input", "audio" };

        public const string Count = "^[1-9][0-9]{0,2}$";

        /// <summary>
        /// The problems that stop a start, none when it may go ahead. `requested` is a call from game code, the
        /// command-line switch or the autostart setting; a release build (`debugBuild` false) also needs the explicit
        /// `allowRelease` setting.
        /// </summary>
        public static List<Obj> Decide(bool requested, bool debugBuild, bool allowRelease)
        {
            var problems = new List<Obj>();
            if (!requested) problems.Add(new Obj().Set("code", "exporter.capture_not_requested"));
            else if (!debugBuild && !allowRelease) problems.Add(new Obj().Set("code", "exporter.capture_release_blocked"));
            return problems;
        }

        /// <summary>
        /// The arguments that start with `--shipcheck-` and are not one of the five, or whose value is wrong, are a
        /// problem, so a typo never silently turns a capture on or off.
        /// </summary>
        public static SwitchArgs ParseSwitch(IEnumerable<string> args)
        {
            var found = new SwitchArgs();
            foreach (var arg in args)
            {
                if (arg == Switch)
                {
                    found.Requested = true;
                }
                else if (arg.StartsWith(Out, System.StringComparison.Ordinal))
                {
                    found.Folder = arg.Substring(Out.Length);
                    if (found.Folder == "" || !Sink.Inside("/x", found.Folder).Ok) Refuse(found, arg);
                }
                else if (arg.StartsWith(SessionArg, System.StringComparison.Ordinal))
                {
                    found.Stem = arg.Substring(SessionArg.Length);
                    if (!Check.Matches(Sink.Stem, found.Stem)) Refuse(found, arg);
                }
                else if (arg.StartsWith(Segments, System.StringComparison.Ordinal))
                {
                    var count = arg.Substring(Segments.Length);
                    if (!Check.Matches(Count, count)) Refuse(found, arg);
                    else found.MaxSegments = int.Parse(count, System.Globalization.CultureInfo.InvariantCulture);
                }
                else if (arg.StartsWith(Kinds, System.StringComparison.Ordinal))
                {
                    var kinds = new List<string>(arg.Substring(Kinds.Length).Split(','));
                    var seen = new HashSet<string>();
                    foreach (var kind in kinds)
                    {
                        if (System.Array.IndexOf(KindNames, kind) < 0 || !seen.Add(kind))
                        {
                            kinds.Clear();
                            Refuse(found, arg);
                            break;
                        }
                    }
                    found.Kinds = kinds;
                }
                else if (arg.StartsWith("--shipcheck-", System.StringComparison.Ordinal))
                {
                    Refuse(found, arg);
                }
            }
            return found;
        }

        private static void Refuse(SwitchArgs found, string arg)
        {
            found.Problems.Add(new Obj().Set("code", "exporter.switch_invalid").Set("argument", Text.Left(arg, 64)));
        }
    }
}
