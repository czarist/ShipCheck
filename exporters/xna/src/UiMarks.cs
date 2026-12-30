using System;
using System.Collections.Generic;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Formats;
using ShipCheck.Exporters.Core.Ui;

namespace ShipCheck.Exporters.Xna
{
    /// <summary>The safe area of a screen at a size, as insets in pixels from the edges of the viewport.</summary>
    public readonly struct UiSafeArea
    {
        public readonly int Left, Top, Right, Bottom;

        public UiSafeArea(int left, int top, int right, int bottom)
        {
            Left = left;
            Top = top;
            Right = right;
            Bottom = bottom;
        }
    }

    /// <summary>
    /// The marks of one call of a UI callback of the game (docs/exporters.md 15.4): the screens it lays out and every
    /// element of each that it wants checked. An element that is not reported is not in the files and cannot be counted.
    /// Use it only during that call and on its thread; a report made afterwards, from any thread, is ignored. A value that
    /// cannot be taken is kept as a problem that refuses the whole export: no report throws into the game.
    /// </summary>
    public sealed class UiRecorder
    {
        /// <summary>
        /// The most element reports one export keeps, over every size and screen: a memory bound, not the formats' limit.
        /// The 40000 elements of the layout files and the 20000 of the contrast ones fit, with room for contrast elements
        /// reported again at other sizes.
        /// </summary>
        internal const int MaxReported = 100000;
        /// <summary>The most `Screen` calls of one export: the 480 layouts of a run at 120 sizes, and some.</summary>
        internal const int MaxScreenCalls = 60000;
        internal const int MaxProblems = 20;

        /// <summary>What the recorders of one export share.</summary>
        internal sealed class Shared
        {
            public int Reported, ScreenCalls;
            public readonly List<Obj> Problems = new List<Obj>();

            public void Problem(Obj problem)
            {
                if (Problems.Count < MaxProblems) Problems.Add(problem);
            }
        }

        internal readonly List<UiScreenMarks> Screens = new List<UiScreenMarks>();
        internal readonly Shared State;
        internal bool Closed;
        private readonly Dictionary<string, UiScreenMarks> _byId = new Dictionary<string, UiScreenMarks>(StringComparer.Ordinal);

        internal readonly int Width, Height;

        internal UiRecorder(Shared state, int width, int height)
        {
            State = state;
            Width = width;
            Height = height;
        }

        /// <summary>Ends the recorder: what another thread is reporting is finished first, and nothing changes afterwards.</summary>
        internal void Close()
        {
            lock (State) Closed = true;
        }

        internal UiScreenMarks Find(string id)
        {
            UiScreenMarks screen;
            return _byId.TryGetValue(id, out screen) ? screen : null;
        }

        /// <summary>
        /// A screen at the size of this call; once per screen per call. `safeArea` left out means that rule does not run.
        /// `backdrop` ("#rrggbb") is the colour behind an element of it that says no background.
        /// </summary>
        public UiScreenMarks Screen(string id, UiSafeArea? safeArea = null, string backdrop = null)
        {
            lock (State) return Open(id, safeArea, backdrop);
        }

        private UiScreenMarks Open(string id, UiSafeArea? safeArea, string backdrop)
        {
            var dead = new UiScreenMarks(this, "", false);
            if (Closed) return dead;
            if (id == null || !Check.Matches(UiContrast.Id, id))
            {
                State.Problem(new Obj().Set("code", "exporter.id_invalid").Set("path", Shown(id)));
                return dead;
            }
            if (_byId.ContainsKey(id))
            {
                State.Problem(Invalid(id, "screen"));
                return dead;
            }
            if (State.ScreenCalls >= MaxScreenCalls)
            {
                if (State.ScreenCalls++ == MaxScreenCalls) State.Problem(Over("screen reports", MaxScreenCalls));
                return dead;
            }
            State.ScreenCalls++;
            var screen = new UiScreenMarks(this, id, true);
            if (safeArea != null)
            {
                var area = safeArea.Value;
                if (area.Left < 0 || area.Top < 0 || area.Right < 0 || area.Bottom < 0
                    || (long)Width - area.Left - area.Right < 1 || (long)Height - area.Top - area.Bottom < 1)
                {
                    State.Problem(Invalid(id, "safe_area"));
                }
                else if ((area.Left | area.Top | area.Right | area.Bottom) != 0) screen.SafeArea = area;
            }
            if (backdrop != null)
            {
                var colour = Colour.Parse(backdrop);
                if (colour == null || colour[3] != 255) State.Problem(Invalid(id, "backdrop"));
                else screen.Backdrop = backdrop;
            }
            _byId[id] = screen;
            Screens.Add(screen);
            return screen;
        }

        /// <summary>A text of the game as it may appear in a log line: no control character, never long.</summary>
        internal static string Shown(string text) { return text == null ? "" : Check.CleanLabel(text, 80); }

        internal static Obj Over(string what, int limit)
        {
            return new Obj().Set("code", XnaMessages.UiLimit).Set("what", what).Set("limit", (long)limit);
        }

        internal static Obj Invalid(string path, string key)
        {
            return new Obj().Set("code", "exporter.mark_invalid").Set("path", path).Set("key", key);
        }
    }

    /// <summary>One screen of a <see cref="UiRecorder"/>. Boxes are in viewport pixels and are rounded outward.</summary>
    public sealed class UiScreenMarks
    {
        private const double Far = 1000000000;

        private readonly UiRecorder _owner;
        private readonly bool _live;
        internal readonly string Id;
        internal string Backdrop;
        internal UiSafeArea? SafeArea;
        internal readonly List<Node> ContrastNodes = new List<Node>();
        internal readonly List<Node> LayoutNodes = new List<Node>();
        private readonly HashSet<string> _contrastIds = new HashSet<string>(StringComparer.Ordinal);
        private readonly Dictionary<string, int> _layoutIds = new Dictionary<string, int>(StringComparer.Ordinal);
        private readonly HashSet<int> _nothingInside = new HashSet<int>();  // an empty clip, or inside one

        internal bool HasContrast(string id) { return _contrastIds.Contains(id); }

        internal UiScreenMarks(UiRecorder owner, string id, bool live)
        {
            _owner = owner;
            Id = id;
            _live = live;
        }

        /// <summary>
        /// An element of the UI contrast export. `kind` is "text", "component" or "exempt". `fg` is "#rrggbb" or
        /// "#rrggbbaa", `bg` opaque; `size` is the text height in pixels and `weight` 1 to 1000. A text or component
        /// without the colours it needs (and a text without its size) is left out and counted.
        /// </summary>
        public void Contrast(string id, string kind, double x, double y, double width, double height,
            string fg = null, string bg = null, int size = 0, int weight = 400)
        {
            lock (_owner.State) AddContrast(id, kind, x, y, width, height, fg, bg, size, weight);
        }

        private void AddContrast(string id, string kind, double x, double y, double width, double height, string fg, string bg, int size, int weight)
        {
            var node = Take(id, x, y, width, height);
            if (node == null) return;
            node.Marks.Set("contrast", kind);
            if (fg != null) node.Marks.Set("fg", fg);
            if (bg != null) node.Marks.Set("bg", bg);
            if (weight != 400) node.Marks.Set("weight", (long)weight);
            // No colour of its own: the Core's default is opaque black, and a colour is never guessed.
            if (size != 0) node.Text = new TextInfo { Size = size, Fg = new[] { 0, 0, 0, 0 } };
            if (!Good(node, id, Core.Ui.Contrast.MarkKeys)) return;
            if (!_contrastIds.Add(id))
            {
                _owner.State.Problem(UiRecorder.Invalid(node.Path, "id"));
                return;
            }
            ContrastNodes.Add(node);
        }

        /// <summary>
        /// An element of the layout stress export. `kind` is "button", "text", "image", "container" or "decor".
        /// `parent` is the id of an element reported before on this screen. `clip`: it cuts its children to its own
        /// box. `scrolls` only with `clip`. `textOverflow` (a text only) is the game's own answer, null when it has none.
        /// An element with an empty box is hidden: it is not written, and when it clips, neither is anything inside it.
        /// </summary>
        public void Layout(string id, string kind, bool interactive, double x, double y, double width, double height,
            string parent = null, int z = 0, bool clip = false, bool scrolls = false, bool? textOverflow = null)
        {
            lock (_owner.State) AddLayout(id, kind, interactive, x, y, width, height, parent, z, clip, scrolls, textOverflow);
        }

        private void AddLayout(string id, string kind, bool interactive, double x, double y, double width, double height,
            string parent, int z, bool clip, bool scrolls, bool? textOverflow)
        {
            var node = Take(id, x, y, width, height);
            if (node == null) return;
            var index = LayoutNodes.Count;
            node.Marks.Set("layout", kind).Set("interactive", interactive);
            if (scrolls) node.Marks.Set("scrolls", true);
            if (!Good(node, id, Core.Ui.Layout.MarkKeys)) return;
            if (scrolls && !clip)
            {
                _owner.State.Problem(UiRecorder.Invalid(node.Path, "scrolls"));
                return;
            }
            if (_layoutIds.ContainsKey(id))
            {
                _owner.State.Problem(UiRecorder.Invalid(node.Path, "id"));
                return;
            }
            if (parent != null)
            {
                int at;
                if (!_layoutIds.TryGetValue(parent, out at))
                {
                    _owner.State.Problem(UiRecorder.Invalid(node.Path, "parent"));
                    return;
                }
                node.Parent = at;
                if (_nothingInside.Contains(at))
                {
                    node.Visible = false;
                    _nothingInside.Add(index);
                }
            }
            if (textOverflow != null && kind != "text")
            {
                _owner.State.Problem(UiRecorder.Invalid(node.Path, "textOverflow"));
                return;
            }
            node.Z = z;
            node.Clips = clip;
            if (textOverflow != null) node.Overflow = new Overflow { Lines = 1, Visible = textOverflow.Value ? 0 : 1 };
            if (clip && (node.Box[2] < 1 || node.Box[3] < 1)) _nothingInside.Add(index);
            _layoutIds[id] = index;
            LayoutNodes.Add(node);
        }

        /// <summary>
        /// The marks and the id of a report, checked when it is made, so that an element that is hidden (and never
        /// judged by the Core) is refused like any other: the Core's rule for marks, then the id grammar of the formats.
        /// </summary>
        private bool Good(Node node, string id, string[] keys)
        {
            var bad = Classify.BadMark(node, keys);
            if (bad != "")
            {
                _owner.State.Problem(UiRecorder.Invalid(node.Path, bad));
                return false;
            }
            Obj problem;
            Classify.ElementId(node, out problem);
            if (problem != null) _owner.State.Problem(problem);
            return problem == null;
        }

        /// <summary>The node of a report, or null when it is not taken (closed, over the cap, or a box that is none).</summary>
        private Node Take(string id, double x, double y, double width, double height)
        {
            if (!_live || _owner.Closed) return null;
            var state = _owner.State;
            if (state.Reported >= UiRecorder.MaxReported)
            {
                if (state.Reported++ == UiRecorder.MaxReported) state.Problem(UiRecorder.Over("element reports", UiRecorder.MaxReported));
                return null;
            }
            state.Reported++;
            var path = Id + "/" + UiRecorder.Shown(id);
            int left, top, wide, high;
            if (!Span(x, width, out left, out wide) || !Span(y, height, out top, out high))
            {
                state.Problem(UiRecorder.Invalid(path, "box"));
                return null;
            }
            var node = new Node { Path = path, Box = new[] { left, top, wide, high } };
            node.Classes.Add("Element");
            node.Marks.Set("id", id);
            return node;
        }

        /// <summary>Start and length in whole pixels, outward; false for a NaN, an infinity, a negative length or a value no screen has.</summary>
        private static bool Span(double start, double length, out int from, out int size)
        {
            from = size = 0;
            // Written so that a NaN fails every comparison.
            if (!(start >= -Far && start <= Far && length >= 0 && length <= Far)) return false;
            from = (int)Math.Floor(start);
            size = length == 0 ? 0 : (int)Math.Ceiling(start + length) - from;
            return true;
        }
    }
}
