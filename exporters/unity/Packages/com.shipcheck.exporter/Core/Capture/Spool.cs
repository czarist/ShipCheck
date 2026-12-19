using System;
using System.IO;

namespace ShipCheck.Exporters.Core.Capture
{
    /// <summary>
    /// A bounded row buffer with a spool file behind it (docs/exporters.md 4.3). Rows of up to four integers go into a
    /// preallocated array; when it is full it is written to the spool file as 64-bit integers, so the memory held is
    /// the buffer, whatever the session length. Put allocates nothing and a flush reuses one byte buffer. At the end
    /// Rewind and Chunk read the rows back in order.
    /// </summary>
    public sealed class Spool
    {
        public const string Suffix = ".shipcheck-spool";
        public const int Cell = 8;

        public string Path = "";
        public int Cols;
        public long Rows;
        public bool Failed;
        public int Error;

        private long[] _buffer = new long[0];
        private byte[] _bytes = new byte[0];
        private int _fill;
        private FileStream _file;

        /// <summary>Opens (and empties) the spool file. False, with Error, when it cannot be created.</summary>
        public bool Open(string spoolPath, int columns, int bufferRows)
        {
            Discard();
            Path = spoolPath;
            Cols = columns;
            Rows = 0;
            _fill = 0;
            Failed = false;
            _buffer = new long[columns * bufferRows];
            _bytes = new byte[_buffer.Length * Cell];
            try
            {
                _file = new FileStream(spoolPath, FileMode.Create, FileAccess.ReadWrite, FileShare.None);
                return true;
            }
            catch (IOException e)
            {
                return Fail(e.HResult);
            }
            catch (UnauthorizedAccessException e)
            {
                return Fail(e.HResult);
            }
        }

        private bool Fail(int error)
        {
            Error = error;
            Failed = true;
            return false;
        }

        /// <summary>One row. The columns past `Cols` are ignored. False once the spool has failed (the row is lost).</summary>
        public bool Put(long a, long b, long c, long d)
        {
            if (Failed) return false;
            var at = _fill;
            _buffer[at] = a;
            _buffer[at + 1] = b;
            if (Cols > 2) _buffer[at + 2] = c;
            if (Cols > 3) _buffer[at + 3] = d;
            _fill = at + Cols;
            Rows++;
            if (_fill > _buffer.Length - Cols) return Flush();
            return true;
        }

        private bool Flush()
        {
            if (_fill == 0) return true;
            try
            {
                Buffer.BlockCopy(_buffer, 0, _bytes, 0, _fill * Cell);
                _file.Write(_bytes, 0, _fill * Cell);
                _fill = 0;
                return true;
            }
            catch (IOException e)
            {
                _fill = 0;
                return Fail(e.HResult);
            }
        }

        /// <summary>Writes what is buffered and goes back to the first row, to read them.</summary>
        public bool Rewind()
        {
            if (Failed || !Flush()) return false;
            _file.Seek(0, SeekOrigin.Begin);
            return true;
        }

        /// <summary>The next `count` rows at most, as a flat array of `Cols` integers per row; empty at the end.</summary>
        public long[] Chunk(int count)
        {
            var wanted = count * Cols * Cell;
            var raw = new byte[wanted];
            var got = 0;
            while (got < wanted)
            {
                var read = _file.Read(raw, got, wanted - got);
                if (read == 0) break;
                got += read;
            }
            var rows = got / (Cols * Cell);
            var cells = new long[rows * Cols];
            Buffer.BlockCopy(raw, 0, cells, 0, cells.Length * Cell);
            return cells;
        }

        /// <summary>Closes the file and deletes it.</summary>
        public void Discard()
        {
            if (_file != null)
            {
                _file.Dispose();
                _file = null;
                try { File.Delete(Path); }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
            _fill = 0;
            Rows = 0;
        }
    }
}
