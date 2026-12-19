using System;
using System.Collections.Generic;
using System.Globalization;
using System.Text;

namespace ShipCheck.Exporters.Core
{
    /// <summary>
    /// The model is plain data with the format's member names (docs/exporters.md 4.1): Obj, List&lt;object&gt;,
    /// string, bool and long. This turns JSON text (a conformance vector, a developer's table) into that data.
    /// Like the Godot core, a number that holds an integer of at most 2^53 - 1 becomes a long (so `3.0` is 3), any
    /// other number stays a double, which a validator refuses as `wrong_type`.
    /// </summary>
    public static class Model
    {
        public const long MaxSafe = 9007199254740991L;
        private const int MaxDepth = 512;

        public sealed class Parsed
        {
            public bool Ok;
            public object Value;
            public int Line;
        }

        /// <summary>Parses `text`; Ok is false when it is not JSON (one value, nothing after it).</summary>
        public static Parsed FromJson(string text)
        {
            var reader = new Reader(text);
            try
            {
                reader.SkipSpace();
                var value = reader.Value(0);
                reader.SkipSpace();
                if (!reader.AtEnd) throw new FormatException("trailing");
                return new Parsed { Ok = true, Value = value, Line = 0 };
            }
            catch (FormatException)
            {
                return new Parsed { Ok = false, Value = null, Line = reader.Line };
            }
        }

        private sealed class Reader
        {
            private readonly string _text;
            private int _at;

            public Reader(string text) { _text = text; }

            public bool AtEnd { get { return _at >= _text.Length; } }

            public int Line
            {
                get
                {
                    var line = 1;
                    for (var i = 0; i < _at && i < _text.Length; i++) if (_text[i] == '\n') line++;
                    return line;
                }
            }

            public void SkipSpace()
            {
                while (_at < _text.Length && (_text[_at] == ' ' || _text[_at] == '\t' || _text[_at] == '\n' || _text[_at] == '\r')) _at++;
            }

            public object Value(int depth)
            {
                if (depth > MaxDepth || AtEnd) throw new FormatException("value");
                var c = _text[_at];
                if (c == '{') return ReadObject(depth);
                if (c == '[') return ReadArray(depth);
                if (c == '"') return ReadString();
                if (c == '-' || (c >= '0' && c <= '9')) return ReadNumber();
                if (Take("true")) return true;
                if (Take("false")) return false;
                if (Take("null")) return null;
                throw new FormatException("value");
            }

            private bool Take(string word)
            {
                if (string.CompareOrdinal(_text, _at, word, 0, word.Length) != 0) return false;
                _at += word.Length;
                return true;
            }

            private Obj ReadObject(int depth)
            {
                var obj = new Obj();
                _at++;
                SkipSpace();
                if (!AtEnd && _text[_at] == '}') { _at++; return obj; }
                while (true)
                {
                    SkipSpace();
                    if (AtEnd || _text[_at] != '"') throw new FormatException("key");
                    var key = ReadString();
                    SkipSpace();
                    if (AtEnd || _text[_at] != ':') throw new FormatException("colon");
                    _at++;
                    SkipSpace();
                    obj[key] = Value(depth + 1);
                    SkipSpace();
                    if (AtEnd) throw new FormatException("end");
                    if (_text[_at] == ',') { _at++; continue; }
                    if (_text[_at] == '}') { _at++; return obj; }
                    throw new FormatException("object");
                }
            }

            private List<object> ReadArray(int depth)
            {
                var list = new List<object>();
                _at++;
                SkipSpace();
                if (!AtEnd && _text[_at] == ']') { _at++; return list; }
                while (true)
                {
                    SkipSpace();
                    list.Add(Value(depth + 1));
                    SkipSpace();
                    if (AtEnd) throw new FormatException("end");
                    if (_text[_at] == ',') { _at++; continue; }
                    if (_text[_at] == ']') { _at++; return list; }
                    throw new FormatException("array");
                }
            }

            private string ReadString()
            {
                var sb = new StringBuilder();
                _at++;
                while (true)
                {
                    if (AtEnd) throw new FormatException("string");
                    var c = _text[_at++];
                    if (c == '"') return sb.ToString();
                    if (c < 0x20) throw new FormatException("control");
                    if (c != '\\') { sb.Append(c); continue; }
                    if (AtEnd) throw new FormatException("escape");
                    var e = _text[_at++];
                    switch (e)
                    {
                        case '"': sb.Append('"'); break;
                        case '\\': sb.Append('\\'); break;
                        case '/': sb.Append('/'); break;
                        case 'b': sb.Append('\b'); break;
                        case 'f': sb.Append('\f'); break;
                        case 'n': sb.Append('\n'); break;
                        case 'r': sb.Append('\r'); break;
                        case 't': sb.Append('\t'); break;
                        case 'u': sb.Append((char)ReadHex()); break;
                        default: throw new FormatException("escape");
                    }
                }
            }

            private int ReadHex()
            {
                if (_at + 4 > _text.Length) throw new FormatException("hex");
                var code = 0;
                for (var i = 0; i < 4; i++)
                {
                    var d = Uri.IsHexDigit(_text[_at]) ? Convert.ToInt32(_text[_at].ToString(), 16) : -1;
                    if (d < 0) throw new FormatException("hex");
                    code = code * 16 + d;
                    _at++;
                }
                return code;
            }

            private object ReadNumber()
            {
                var start = _at;
                if (_text[_at] == '-') _at++;
                if (AtEnd) throw new FormatException("number");
                if (_text[_at] == '0') _at++;
                else if (_text[_at] >= '1' && _text[_at] <= '9') Digits();
                else throw new FormatException("number");
                if (!AtEnd && _text[_at] == '.')
                {
                    _at++;
                    if (Digits() == 0) throw new FormatException("number");
                }
                if (!AtEnd && (_text[_at] == 'e' || _text[_at] == 'E'))
                {
                    _at++;
                    if (!AtEnd && (_text[_at] == '+' || _text[_at] == '-')) _at++;
                    if (Digits() == 0) throw new FormatException("number");
                }
                var number = double.Parse(_text.Substring(start, _at - start), NumberStyles.Float, CultureInfo.InvariantCulture);
                return Integers(number);
            }

            private int Digits()
            {
                var count = 0;
                while (!AtEnd && _text[_at] >= '0' && _text[_at] <= '9') { _at++; count++; }
                return count;
            }
        }

        /// <summary>A double that holds an integer of at most 2^53 - 1 becomes a long, anything else stays a double.</summary>
        public static object Integers(double number)
        {
            if (number == Math.Floor(number) && Math.Abs(number) <= MaxSafe) return (long)number;
            return number;
        }

        /// <summary>A deep copy of a model (Obj, List, scalars).</summary>
        public static object Copy(object value)
        {
            var obj = value as Obj;
            if (obj != null)
            {
                var copy = new Obj();
                foreach (var pair in obj) copy[pair.Key] = Copy(pair.Value);
                return copy;
            }
            var list = value as List<object>;
            if (list != null)
            {
                var copy = new List<object>(list.Count);
                foreach (var item in list) copy.Add(Copy(item));
                return copy;
            }
            return value;
        }
    }
}
