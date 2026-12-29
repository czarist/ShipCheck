using System;
using System.Collections.Generic;
using System.Linq;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// The developer's declarations of a session stability counter set and of an input sequence mapping (docs/exporters.md
    /// 3.5 and 3.7), the same cases as the Godot core. The tables of sources below are test data: the engine's own table is
    /// the seam's.
    /// </summary>
    public class MappingTests
    {
        private static List<object> L(params object[] items) { return new List<object>(items); }

        private static Dictionary<string, SourceInfo> CounterSources()
        {
            return new Dictionary<string, SourceInfo>
            {
                { "memory_static", new SourceInfo("memory", "bytes") },
                { "orphan_node_count", new SourceInfo("objects", "count") },
                { "video_memory", new SourceInfo("gpu_memory", "bytes") },
            };
        }

        private static Dictionary<string, SourceSpec> Specs()
        {
            return new Dictionary<string, SourceSpec>
            {
                { "joy_axis", new SourceSpec("gamepad", true, "axis", "trigger") },
                { "joy_button", new SourceSpec("gamepad", true, "button") },
                { "physical_key", new SourceSpec("keyboard", false, "button") },
                { "mouse_button", new SourceSpec("mouse", false, "button") },
            };
        }

        // ------------------------------------------------------------------------------------------------ counters

        [Fact]
        public void A_counter_declaration_gives_kind_and_unit_from_the_source_or_from_the_developer()
        {
            Func<long> files = () => 3;
            var parsed = Counters.Parse(L(new Obj().Set("id", "ram").Set("source", "memory_static"), new Obj().Set("id", "orphans").Set("source", "orphan_node_count").Set("maxGrowthPerMinute", 3L),
                new Obj().Set("id", "pool").Set("kind", "other").Set("unit", "count"), new Obj().Set("id", "files").Set("kind", "handles").Set("unit", "count").Set("callable", files)), CounterSources());
            Assert.True(parsed.Ok);
            Assert.Empty(parsed.Problems);
            Assert.True(Deep.Equal(L(new Obj().Set("id", "ram").Set("kind", "memory").Set("unit", "bytes"), new Obj().Set("id", "orphans").Set("kind", "objects").Set("unit", "count").Set("maxGrowthPerMinute", 3L),
                new Obj().Set("id", "pool").Set("kind", "other").Set("unit", "count"), new Obj().Set("id", "files").Set("kind", "handles").Set("unit", "count")), new List<object>(parsed.Resources)));
            Assert.Equal(new[] { "memory_static", "orphan_node_count", "", "" }, parsed.Sources);
            Assert.Null(parsed.Callables[0]);
            Assert.Same(files, parsed.Callables[3]);
        }

        [Fact]
        public void A_wrong_counter_declaration_is_refused_with_its_reason()
        {
            var cases = new Dictionary<string, object[]>
            {
                { "none_declared", new object[] { L(), "none_declared" } },
                { "not a list", new object[] { "x", "none_declared" } },
                { "not_an_object", new object[] { L(5L), "not_an_object" } },
                { "unknown_key", new object[] { L(new Obj().Set("id", "a").Set("source", "memory_static").Set("color", 1L)), "unknown_key" } },
                { "id_missing", new object[] { L(new Obj().Set("source", "memory_static")), "id_missing" } },
                { "source_unknown", new object[] { L(new Obj().Set("id", "a").Set("source", "thread_count")), "source_unknown" } },
                { "source type", new object[] { L(new Obj().Set("id", "a").Set("source", 5L)), "source_unknown" } },
                { "source_with_kind", new object[] { L(new Obj().Set("id", "a").Set("source", "memory_static").Set("kind", "memory")), "source_with_kind" } },
                { "source_with_unit", new object[] { L(new Obj().Set("id", "a").Set("source", "memory_static").Set("unit", "bytes")), "source_with_kind" } },
                { "no kind", new object[] { L(new Obj().Set("id", "a").Set("unit", "bytes")), "kind_missing" } },
                { "no unit", new object[] { L(new Obj().Set("id", "a").Set("kind", "memory")), "kind_missing" } },
                { "callable_invalid", new object[] { L(new Obj().Set("id", "a").Set("kind", "other").Set("unit", "count").Set("callable", "f")), "callable_invalid" } },
            };
            foreach (var pair in cases)
            {
                var found = Counters.Parse(pair.Value[0], CounterSources());
                Assert.False(found.Ok, pair.Key);
                Assert.Equal("exporter.counter_invalid", found.Problems[0]["code"]);
                Assert.Equal(pair.Value[1], found.Problems[0]["reason"]);
            }
            var long64 = Counters.Parse(L(new Obj().Set("id", new string('x', 100)).Set("source", "thread_count")), CounterSources());
            Assert.Equal(64, ((string)long64.Problems[0]["id"]).Length);
            Assert.Equal(0L, Counters.Parse(L(5L), CounterSources()).Problems[0]["position"]);
        }

        [Fact]
        public void The_counter_interval_is_an_int_from_100_ms_to_a_minute()
        {
            Assert.True(Counters.IntervalOk(100L) && Counters.IntervalOk(60000L));
            Assert.False(Counters.IntervalOk(99L) || Counters.IntervalOk(60001L) || Counters.IntervalOk("5") || Counters.IntervalOk(5.5));
        }

        // ------------------------------------------------------------------------------------------------ input mapping

        private static List<object> Pad(params object[] controls)
        {
            return L(new Obj().Set("id", "pad").Set("kind", "gamepad").Set("controls", new List<object>(controls)));
        }

        private static Obj C(string name, string type) { return new Obj().Set("name", name).Set("type", type); }

        private static string Reason(object declared)
        {
            var found = InputMapping.Parse(declared, Specs());
            return found.Ok ? "ok" : (string)found.Problems[0]["reason"];
        }

        [Fact]
        public void A_declaration_gives_the_format_devices_the_sources_the_applied_reads_and_the_names()
        {
            var found = InputMapping.Parse(L(
                new Obj().Set("id", "pad").Set("kind", "gamepad").Set("controls", L(
                    C("left_x", "axis").Set("stick", "left").Set("source", new Obj().Set("joy_axis", 0L)).Set("applied", new Obj().Set("negative", "left").Set("positive", "right")),
                    C("left_y", "axis").Set("stick", "left").Set("source", new Obj().Set("joy_axis", 1L).Set("joy_device", 2L)),
                    C("trigger_r", "trigger").Set("source", new Obj().Set("joy_axis", 5L)).Set("applied", new Obj().Set("action", "gas")),
                    C("button_a", "button").Set("source", new Obj().Set("joy_button", 0L)).Set("applied", new Obj().Set("call", true)))),
                new Obj().Set("id", "kb").Set("kind", "keyboard").Set("controls", L(C("space", "button").Set("source", new Obj().Set("physical_key", 32L)))),
                new Obj().Set("id", "mouse").Set("kind", "mouse").Set("controls", L(C("left", "button").Set("source", new Obj().Set("mouse_button", 1L)), C("wheel", "axis")))), Specs());
            Assert.Empty(found.Problems);
            Assert.True(found.Ok);
            Assert.True(Deep.Equal(new Obj().Set("name", "left_x").Set("type", "axis").Set("stick", "left"), ((List<object>)found.Devices[0]["controls"])[0]));
            Assert.True(Deep.Equal(new Obj().Set("name", "wheel").Set("type", "axis"), ((List<object>)found.Devices[2]["controls"])[1]));
            Assert.Empty(InputSequence.Validate(new Obj().Set("devices", found.Devices.Cast<object>().ToList()).Set("events", L())));
            Assert.Equal(6, found.Sources.Count);
            Assert.Equal(-1, found.Sources["joy_axis:0"].Pad);
            Assert.Equal(2, found.Sources["joy_axis:1@2"].Pad);
            Assert.Equal(1, found.Sources["joy_axis:1@2"].Control);
            Assert.Equal(1, found.Sources["physical_key:32"].Device);
            Assert.Equal(3, found.Applied.Count);
            Assert.Equal("left", found.Applied[0].Negative);
            Assert.Equal("right", found.Applied[0].Positive);
            Assert.Equal("gas", found.Applied[1].Action);
            Assert.Equal(2, found.Applied[1].Control);
            Assert.True(found.Applied[2].Call);
            Assert.Equal(new[] { 1, 0 }, found.Names["kb/space"]);
            Assert.Equal(new[] { 2, 1 }, found.Names["mouse/wheel"]);
        }

        [Fact]
        public void A_wrong_declaration_is_refused_with_its_reason_and_nothing_is_renamed()
        {
            Func<string, string, Obj> ax = (n, t) => C(n, t);
            var cases = new List<Tuple<string, object, string>>
            {
                Tuple.Create("none", (object)L(), "none_declared"), Tuple.Create("not a list", (object)"x", "none_declared"), Tuple.Create("device", (object)L(5L), "device_invalid"),
                Tuple.Create("no controls", (object)L(new Obj().Set("id", "pad").Set("kind", "gamepad")), "device_invalid"),
                Tuple.Create("no id", (object)L(new Obj().Set("kind", "gamepad").Set("controls", L())), "device_invalid"),
                Tuple.Create("control", (object)Pad(5L), "control_invalid"), Tuple.Create("no name", (object)Pad(new Obj().Set("type", "axis")), "control_invalid"),
                Tuple.Create("key", (object)Pad(C("a", "axis").Set("colour", 1L)), "unknown_key"),
                Tuple.Create("source type", (object)Pad(C("a", "axis").Set("source", 5L)), "source_invalid"),
                Tuple.Create("two sources", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_button", 1L))), "source_invalid"),
                Tuple.Create("no source key", (object)Pad(C("a", "axis").Set("source", new Obj())), "source_invalid"),
                Tuple.Create("unknown source key", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_stick", 0L))), "source_invalid"),
                Tuple.Create("negative code", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", -1L))), "source_invalid"),
                Tuple.Create("code type", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", "0"))), "source_invalid"),
                Tuple.Create("pad on a key", (object)L(new Obj().Set("id", "kb").Set("kind", "keyboard").Set("controls", L(C("b", "button").Set("source", new Obj().Set("physical_key", 1L).Set("joy_device", 0L))))), "source_invalid"),
                Tuple.Create("pad type", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", "0"))), "source_invalid"),
                Tuple.Create("pad negative", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", -2L))), "source_invalid"),
                Tuple.Create("pad past 32 bits", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", 4294967296L))), "source_invalid"),
                Tuple.Create("button on an axis", (object)Pad(C("a", "button").Set("source", new Obj().Set("joy_axis", 0L))), "source_type"),
                Tuple.Create("axis on a button", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_button", 0L))), "source_type"),
                Tuple.Create("key on a pad", (object)Pad(C("b", "button").Set("source", new Obj().Set("physical_key", 5L))), "source_type"),
                Tuple.Create("no device kind", (object)L(new Obj().Set("id", "x").Set("controls", L(C("b", "button").Set("source", new Obj().Set("joy_button", 0L))))), "source_type"),
                Tuple.Create("same source twice", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L)), C("b", "axis").Set("source", new Obj().Set("joy_axis", 0L))), "source_duplicate"),
                Tuple.Create("any pad then a pad", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L)), C("b", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", 1L))), "source_duplicate"),
                Tuple.Create("a pad then any pad", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", 1L)), C("b", "axis").Set("source", new Obj().Set("joy_axis", 0L))), "source_duplicate"),
                Tuple.Create("same pad twice", (object)Pad(C("a", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", 1L)), C("b", "axis").Set("source", new Obj().Set("joy_axis", 0L).Set("joy_device", 1L))), "source_duplicate"),
                Tuple.Create("applied type", (object)Pad(C("a", "axis").Set("applied", "x")), "applied_invalid"),
                Tuple.Create("axis with an action", (object)Pad(C("a", "axis").Set("applied", new Obj().Set("action", "x"))), "applied_invalid"),
                Tuple.Create("axis with one action", (object)Pad(C("a", "axis").Set("applied", new Obj().Set("negative", "x"))), "applied_invalid"),
                Tuple.Create("axis action type", (object)Pad(C("a", "axis").Set("applied", new Obj().Set("negative", "x").Set("positive", 5L))), "applied_invalid"),
                Tuple.Create("button with two", (object)Pad(C("b", "button").Set("applied", new Obj().Set("negative", "x").Set("positive", "y"))), "applied_invalid"),
                Tuple.Create("button action type", (object)Pad(C("b", "button").Set("applied", new Obj().Set("action", 5L))), "applied_invalid"),
                Tuple.Create("call is not true", (object)Pad(C("b", "button").Set("applied", new Obj().Set("call", false))), "applied_invalid"),
            };
            foreach (var item in cases) Assert.Equal(item.Item3, Reason(item.Item2));
            var found = InputMapping.Parse(Pad(C("a", "axis").Set("colour", 1L)), Specs());
            Assert.True(Deep.Equal(new Obj().Set("code", "exporter.input_mapping_invalid").Set("device", "pad").Set("control", "a").Set("reason", "unknown_key"), found.Problems[0]));
            Assert.Equal(64, ((string)InputMapping.Parse(L(new Obj().Set("id", new string('x', 100)).Set("kind", "gamepad").Set("controls", L(5L))), Specs()).Problems[0]["device"]).Length);
            var twice = Pad(C("a", "axis"), C("a", "axis"));
            var parsed = InputMapping.Parse(twice, Specs());
            Assert.True(parsed.Ok);
            Assert.Single(InputSequence.Validate(new Obj().Set("devices", parsed.Devices.Cast<object>().ToList()).Set("events", L())));
            Assert.Equal("gamepad", InputMapping.Parse(Pad(), Specs()).Devices[0]["kind"]);
            Assert.False(InputMapping.Parse(L(new Obj().Set("id", "x").Set("controls", L())), Specs()).Devices[0].Has("kind"));
        }

        [Fact]
        public void Source_keys_name_the_pad_only_when_one_is_given()
        {
            Assert.Equal("joy_axis:3", InputMapping.KeyOf("joy_axis", 3, -1));
            Assert.Equal("joy_axis:3@0", InputMapping.KeyOf("joy_axis", 3, 0));
        }
    }
}
