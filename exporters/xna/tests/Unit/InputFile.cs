using System;
using System.Collections.Generic;
using ShipCheck.Exporters.Core;
using ShipCheck.Exporters.Core.Capture;
using ShipCheck.Exporters.Core.Formats;

namespace ShipCheck.Exporters.Tests
{
    /// <summary>The Core's validator over an input sequence read from a file: a model holds `v` in millionths, a file in units.</summary>
    internal static class InputFile
    {
        public static List<Obj> Validate(object parsed)
        {
            var model = new Obj();
            foreach (var pair in (Obj)parsed) model[pair.Key] = pair.Value;
            foreach (var array in new[] { "events", "applied" })
            {
                if (!model.Has(array)) continue;
                var rows = new List<object>();
                foreach (List<object> row in (List<object>)model[array])
                {
                    if (row.Count != 4)  // not a row of the format: the validator refuses it as it is
                    {
                        rows.Add(row);
                        continue;
                    }
                    rows.Add(new List<object> { row[0], row[1], row[2], Conversion.Millionths(Convert.ToDouble(row[3])) });
                }
                model[array] = rows;
            }
            return InputSequence.Validate(model);
        }
    }
}
