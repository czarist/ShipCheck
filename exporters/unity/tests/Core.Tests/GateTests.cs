using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Xunit;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>
    /// Fault injection for the coverage gate (docs/exporters.md 6.1): hand-made Cobertura reports that are below 80% for
    /// lines, for methods and for the class rule, each alone, must end in exit 3; an empty report must fail; a report that
    /// cannot be read ends in 2. Without these a gate that always passed would pass the real run too.
    /// </summary>
    public class GateTests
    {
        /// <summary>A method: its lines as (number, hits).</summary>
        private sealed class M
        {
            public readonly List<KeyValuePair<int, int>> Lines = new List<KeyValuePair<int, int>>();

            /// <summary>`count` lines, the first `hit` of them executed.</summary>
            public M(int count, int hit, int from = 1)
            {
                for (var i = 0; i < count; i++) Lines.Add(new KeyValuePair<int, int>(from + i, i < hit ? 1 : 0));
            }
        }

        private static string Report(params KeyValuePair<string, M[]>[] classes)
        {
            var xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><coverage><packages><package name=\"p\"><classes>");
            var next = 1;
            foreach (var cls in classes)
            {
                xml.Append("<class name=\"" + System.Security.SecurityElement.Escape(cls.Key) + "\" filename=\"" + cls.Key.Replace('<', '_').Replace('>', '_') + ".cs\"><methods>");
                var all = new StringBuilder();
                var at = 0;
                foreach (var method in cls.Value)
                {
                    xml.Append("<method name=\"m" + (at++) + "\" signature=\"()\"><lines>");
                    foreach (var line in method.Lines)
                    {
                        var entry = "<line number=\"" + (next + line.Key) + "\" hits=\"" + line.Value + "\"/>";
                        xml.Append(entry);
                        all.Append(entry);
                    }
                    xml.Append("</lines></method>");
                }
                xml.Append("</methods><lines>" + all + "</lines></class>");
                next += 100000;
            }
            return xml.Append("</classes></package></packages></coverage>").ToString();
        }

        private static KeyValuePair<string, M[]> Class(string name, params M[] methods) { return new KeyValuePair<string, M[]>(name, methods); }

        private static int Run(string xml, out string output)
        {
            var path = Path.Combine(Path.GetTempPath(), "gate-" + Guid.NewGuid().ToString("N") + ".xml");
            File.WriteAllText(path, xml);
            try
            {
                var text = new StringWriter();
                var code = Gate.Run(new[] { path }, text, new StringWriter());
                output = text.ToString();
                return code;
            }
            finally
            {
                File.Delete(path);
            }
        }

        private static M[] Many(int count, Func<int, M> make) { return Enumerable.Range(0, count).Select(make).ToArray(); }

        [Fact]
        public void A_report_that_meets_every_measure_passes()
        {
            string output;
            var code = Run(Report(Class("A", new M(5, 5), new M(5, 5)), Class("B", new M(3, 3))), out output);
            Assert.Equal(0, code);
            Assert.Contains("Lines", output);
            Assert.DoesNotContain("BELOW", output);
        }

        [Fact]
        public void Lines_below_80_percent_alone_fail_with_exit_3()
        {
            // Eight one-line methods fully run and two long methods that ran one line each: methods 100%, the class
            // counts (8 of 10 methods ran every line), the lines are 10 of 208.
            var methods = Many(8, i => new M(1, 1, i * 3 + 1)).Concat(new[] { new M(100, 1, 1000), new M(100, 1, 2000) }).ToArray();
            string output;
            Assert.Equal(3, Run(Report(Class("A", methods)), out output));
            Assert.Contains("Lines", output);
            Assert.Matches(@"Lines\s+\d+\.\d+% \(\d+ of \d+\)\s+BELOW 80%", output);
            Assert.DoesNotMatch(@"Methods.*BELOW", output);
            Assert.DoesNotMatch(@"Classes.*BELOW", output);
        }

        [Fact]
        public void Methods_below_80_percent_alone_fail_with_exit_3()
        {
            // Four counted classes of five methods, one of them never run (16 of 20 ran), and a fifth class of ten
            // methods that never ran: methods are 16 of 30, classes 4 of 5, lines are dominated by one long method.
            var counted = Enumerable.Range(0, 4).Select(c => Class("C" + c, new[] { new M(c == 0 ? 10000 : 1, c == 0 ? 10000 : 1) }.Concat(Many(3, i => new M(1, 1, 20000 + i * 10))).Concat(new[] { new M(1, 0, 30000) }).ToArray())).ToList();
            counted.Add(Class("Dead", Many(10, i => new M(1, 0, i + 1))));
            string output;
            Assert.Equal(3, Run(Report(counted.ToArray()), out output));
            Assert.Matches(@"Methods\s+\d+\.\d+% \(\d+ of \d+\)\s+BELOW 80%", output);
            Assert.DoesNotMatch(@"Lines.*BELOW", output);
            Assert.DoesNotMatch(@"Classes.*BELOW", output);
        }

        [Fact]
        public void The_class_rule_below_80_percent_alone_fails_with_exit_3()
        {
            // Every method ran 9 of its 10 lines: lines 90%, methods 100%, but no method ran every line, so the class
            // does not count.
            string output;
            Assert.Equal(3, Run(Report(Class("A", Many(10, i => new M(10, 9, i * 20 + 1)))), out output));
            Assert.Matches(@"Classes\s+0\.00% \(0 of 1\)\s+BELOW 80%", output);
            Assert.DoesNotMatch(@"Lines.*BELOW", output);
            Assert.DoesNotMatch(@"Methods.*BELOW", output);
            Assert.Contains("not counted: A (0 of 10 methods ran every line)", output);
            Assert.Contains("partial: A.m0() (9 of 10 lines)", output);
        }

        [Fact]
        public void A_class_with_no_method_that_ran_does_not_count_even_if_it_has_no_partial_method()
        {
            string output;
            Assert.Equal(3, Run(Report(Class("Never", new M(5, 0)), Class("Good", new M(5, 5))), out output));
            Assert.Matches(@"Classes\s+50\.00% \(1 of 2\)\s+BELOW 80%", output);
        }

        [Fact]
        public void An_empty_report_fails_and_so_does_a_report_with_classes_but_no_lines()
        {
            string output;
            Assert.Equal(3, Run("<coverage/>", out output));
            Assert.Contains("BELOW 80%", output);
            Assert.Equal(3, Run(Report(), out output));
            Assert.Equal(3, Run(Report(Class("A")), out output));
        }

        [Fact]
        public void A_compiler_generated_class_counts_for_lines_only()
        {
            string output;
            // The closure's lines are hit, its methods are not counted: the class `A` is the only counted class.
            Assert.Equal(0, Run(Report(Class("A", new M(5, 5)), Class("A/<>c", new M(5, 5), new M(5, 0))), out output));
            Assert.Matches(@"Classes\s+100\.00% \(1 of 1\)", output);
            // An unrun closure still lowers the lines.
            Assert.Equal(3, Run(Report(Class("A", new M(5, 5)), Class("A/<>c", new M(100, 0))), out output));
            Assert.Matches(@"Lines\s+\d+\.\d+% \(5 of 105\)\s+BELOW 80%", output);
        }

        [Fact]
        public void A_report_that_cannot_be_read_or_no_report_ends_in_2()
        {
            var error = new StringWriter();
            Assert.Equal(2, Gate.Run(new string[0], new StringWriter(), error));
            Assert.Contains("usage", error.ToString());
            error = new StringWriter();
            Assert.Equal(2, Gate.Run(new[] { Path.Combine(Path.GetTempPath(), "gate-missing-" + Guid.NewGuid().ToString("N") + ".xml") }, new StringWriter(), error));
            Assert.Contains("cannot read", error.ToString());
            var bad = Path.Combine(Path.GetTempPath(), "gate-bad-" + Guid.NewGuid().ToString("N") + ".xml");
            File.WriteAllText(bad, "<coverage><unclosed>");
            try
            {
                error = new StringWriter();
                Assert.Equal(2, Gate.Run(new[] { bad }, new StringWriter(), error));
            }
            finally
            {
                File.Delete(bad);
            }
        }

        private static int RunRaw(string xml, out string error)
        {
            var path = Path.Combine(Path.GetTempPath(), "gate-raw-" + Guid.NewGuid().ToString("N") + ".xml");
            File.WriteAllText(path, xml);
            try
            {
                var text = new StringWriter();
                var code = Gate.Run(new[] { path }, new StringWriter(), text);
                error = text.ToString();
                return code;
            }
            finally
            {
                File.Delete(path);
            }
        }

        [Fact]
        public void A_line_count_that_is_not_a_number_ends_in_2_not_in_a_crash()
        {
            string error;
            var good = "<coverage><packages><package><classes><class name=\"A\" filename=\"a.cs\"><methods><method name=\"m\" signature=\"()\"><lines><line number=\"1\" hits=\"HITS\"/></lines></method></methods><lines><line number=\"1\" hits=\"HITS\"/></lines></class></classes></package></packages></coverage>";
            Assert.Equal(2, RunRaw(good.Replace("HITS", "many"), out error));
            Assert.Contains("cannot read", error);
            Assert.Equal(2, RunRaw(good.Replace("HITS", "99999999999999999999"), out error));
            Assert.Equal(2, RunRaw(good.Replace(" hits=\"HITS\"", ""), out error));
            Assert.Equal(0, RunRaw(good.Replace("HITS", "3"), out error));
        }

        [Fact]
        public void A_report_the_user_may_not_read_ends_in_2()
        {
            var path = Path.Combine(Path.GetTempPath(), "gate-locked-" + Guid.NewGuid().ToString("N") + ".xml");
            File.WriteAllText(path, "<coverage/>");
            File.SetUnixFileMode(path, UnixFileMode.None);
            try
            {
                var error = new StringWriter();
                Assert.Equal(2, Gate.Run(new[] { path }, new StringWriter(), error));
                Assert.Contains("cannot read", error.ToString());
            }
            finally
            {
                File.SetUnixFileMode(path, UnixFileMode.UserRead | UnixFileMode.UserWrite);
                File.Delete(path);
            }
        }

        [Fact]
        public void Two_reports_are_merged_by_file_and_line()
        {
            var a = Path.Combine(Path.GetTempPath(), "gate-a-" + Guid.NewGuid().ToString("N") + ".xml");
            var b = Path.Combine(Path.GetTempPath(), "gate-b-" + Guid.NewGuid().ToString("N") + ".xml");
            File.WriteAllText(a, Report(Class("A", new M(10, 5))));
            File.WriteAllText(b, Report(Class("A", new M(10, 5))));
            try
            {
                var text = new StringWriter();
                Gate.Run(new[] { a, b }, text, new StringWriter());
                Assert.Contains("(5 of 10)", text.ToString());
            }
            finally
            {
                File.Delete(a);
                File.Delete(b);
            }
        }
    }
}
