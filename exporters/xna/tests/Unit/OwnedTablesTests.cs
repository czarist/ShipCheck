using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Xna;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// E60: the settings are the game's own objects, and it may change them while the session records. Each case runs
    /// twice, left alone and changed after `Start`, and both must write the same files with the same notes.
    /// </summary>
    public partial class SessionTests
    {
        private sealed class Given
        {
            public ShipCheckOptions Options;
            public Obj Scenes = O().Set("menu", "menu").Set("level", "level_1");
            public Obj Budget = O().Set("default", O().Set("maxDrawCalls", 9L));
            public List<object> Visuals = L("icon", "flash");
            public List<object> Cues = L(O().Set("id", "beep").Set("role", "gameplay").Set("alternatives", L("icon")),
                O().Set("id", "boom").Set("role", "gameplay").Set("alternatives", L("flash")));
            public List<object> Controls = L(Control("a", "button", "pad_button", 4096), Control("b", "button", "pad_button", 8192));
            public List<object> Resources = L(O().Set("id", "threads").Set("source", "threads"), Resource("own"));
        }

        private static string Recorded(Action<Given> change)
        {
            var host = new FakeHost();
            var given = new Given();
            var options = given.Options = Options(new List<string>(), All);
            options.Scenes = given.Scenes;
            options.Budget = given.Budget;
            options.Audio = O().Set("cues", given.Cues).Set("visuals", given.Visuals);
            options.Input = O().Set("devices", L(O().Set("id", "pad").Set("kind", "gamepad").Set("controls", given.Controls)));
            options.Stability = O().Set("interval_ms", 100L).Set("resources", given.Resources);
            var session = ShipCheckSession.Over(host, options);
            Assert.Empty(session.Start());
            if (change != null) change(given);
            foreach (var scene in new[] { "menu", "level", "level" })
            {
                session.Scene(scene);
                session.Counter("own", 5);
                Turn(session, host, 4, 200000);
                session.Cue("boom");
                session.Visual("flash");
            }
            var summary = session.Stop();
            var files = Json(options.DataFolder);
            return string.Join("", files.Select(f => Path.GetFileName(f) + "\n" + Env.Read(f)))
                + summary.State + " " + string.Join(",", summary.Notes.Select(n => Core.Text.Str(n["code"])));
        }

        private static void RecordedSame(Action<Given> change) { Assert.Equal(Recorded(null), Recorded(change)); }

        [Fact]
        public void The_session_keeps_its_scenes_when_the_game_changes_them() { RecordedSame(g => g.Scenes["level"] = 5L); }

        [Fact]
        public void The_session_keeps_its_budget_when_the_game_changes_it() { RecordedSame(g => ((Obj)g.Budget["default"])["maxDrawCalls"] = -1L); }

        [Fact]
        public void The_session_keeps_its_cue_catalogue_when_the_game_changes_it() { RecordedSame(g => g.Cues.RemoveAt(0)); }

        [Fact]
        public void The_session_keeps_its_visuals_when_the_game_changes_them() { RecordedSame(g => g.Visuals.Clear()); }

        [Fact]
        public void The_session_is_not_reached_by_changed_devices() { RecordedSame(g => g.Controls.Clear()); }

        [Fact]
        public void The_session_is_not_reached_by_changed_resources() { RecordedSame(g => g.Resources.Clear()); }

        [Fact]
        public void The_session_keeps_what_it_started_with_when_the_game_replaces_its_options()
        {
            RecordedSame(g =>
            {
                g.Options.Scenes = O();
                g.Options.Budget = null;
                g.Options.Audio = null;
                g.Options.Input = null;
                g.Options.Stability = null;
            });
        }
    }
}
