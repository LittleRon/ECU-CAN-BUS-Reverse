using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Ports;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace CanSignalLab
{
    sealed class Frame
    {
        public readonly double Time;
        public readonly string Bus;
        public readonly string Id;
        public readonly byte[] Data;
        public int Address { get { return int.Parse(Id, NumberStyles.HexNumber); } }
        public string Key { get { return Bus + "/" + Id; } }
        public string Hex { get { return BitConverter.ToString(Data).Replace("-", " "); } }
        public static readonly CultureInfo Invariant = CultureInfo.InvariantCulture;
        public const string CsvHeader = "time_seconds,bus,id_hex,dlc,data_hex";

        Frame(double time, string bus, string id, byte[] data)
        {
            Time = time;
            Bus = bus;
            Id = id;
            Data = data;
        }

        public string Csv()
        {
            return string.Format(Invariant, "{0:0.000000},{1},{2},{3},{4}", Time, Bus, Id, Data.Length, Hex);
        }

        public static Frame Create(double time, string bus, string id, string data, int length = -1)
        {
            if (double.IsInfinity(time) || double.IsNaN(time) || time < 0) return null;
            if (!Regex.IsMatch(bus, @"\A[\w.:-]{1,40}\z")) return null;
            if (!Regex.IsMatch(id, @"\A(?:[0-9A-Fa-f]{3}|[0-9A-Fa-f]{8})\z")) return null;
            int address;
            if (!int.TryParse(id, NumberStyles.HexNumber, Invariant, out address) ||
                address < 0 || address > (id.Length == 3 ? 0x7ff : 0x1fffffff)) return null;
            data = data.Replace(" ", "");
            if (data.Length > 16 || data.Length % 2 != 0 || (length >= 0 && data.Length != length * 2))
                return null;
            var bytes = new byte[data.Length / 2];
            for (int i = 0; i < bytes.Length; i++)
                if (!byte.TryParse(data.Substring(i * 2, 2), NumberStyles.AllowHexSpecifier, Invariant, out bytes[i]))
                    return null;
            return new Frame(time, bus, id.ToUpperInvariant(), bytes);
        }

        static readonly Regex Spaced = new Regex(@"\A([\da-fA-F]{3}|[\da-fA-F]{8})(?: +([0-8]))?((?: +[\da-fA-F]{2}){0,8})\z", RegexOptions.Compiled);
        static readonly Regex Dump = new Regex(@"\A(?:\(([\d.]+)\)\s+)?([\w.:-]+)\s+([\da-fA-F]{3}|[\da-fA-F]{8})(?:#([\da-fA-F]{0,16})|\s+\[([0-8])\]\s*([\da-fA-F ]*))\z", RegexOptions.Compiled);
        static readonly Regex Slcan = new Regex(@"\A(?:t([\da-fA-F]{3})|T([\da-fA-F]{8}))([0-8])([\da-fA-F]*)\z", RegexOptions.Compiled);

        public static Frame FromElm(string line, string bus, double time)
        {
            var m = Spaced.Match(line.Trim());
            if (!m.Success) return null;
            return Create(time, bus, m.Groups[1].Value, m.Groups[3].Value,
                m.Groups[2].Success ? int.Parse(m.Groups[2].Value) : -1);
        }

        public static Frame FromSlcan(string line, string bus, double time)
        {
            var m = Slcan.Match(line);
            if (!m.Success) return null;
            string id = m.Groups[1].Success ? m.Groups[1].Value : m.Groups[2].Value;
            int len = int.Parse(m.Groups[3].Value);
            string data = m.Groups[4].Value;
            if (data.Length == len * 2 + 4) data = data.Substring(0, len * 2);
            return Create(time, bus, id, data, len);
        }

        public static Frame FromLog(string line, double fallbackTime)
        {
            string[] csv = line.Split(',');
            double time;
            int length;
            if (csv.Length == 5 &&
                double.TryParse(csv[0], NumberStyles.Float, Invariant, out time) &&
                int.TryParse(csv[3], out length) && length >= 0 && length <= 8)
                return Create(time, csv[1].Trim(), csv[2].Trim(), csv[4].Trim(), length);
            bool extended;
            uint address;
            if (csv.Length >= 6 && bool.TryParse(csv[2], out extended) &&
                double.TryParse(csv[0], NumberStyles.Float, Invariant, out time) &&
                uint.TryParse(csv[1], NumberStyles.HexNumber, Invariant, out address))
            {
                if (address > (extended ? 0x1fffffffu : 0x7ffu)) return null;
                var direction = csv[3].Trim();
                int busColumn = direction.Equals("Rx", StringComparison.OrdinalIgnoreCase) ||
                    direction.Equals("Tx", StringComparison.OrdinalIgnoreCase) ? 4 : 3;
                if (csv.Length <= busColumn + 1 || !int.TryParse(csv[busColumn + 1], out length) ||
                    length < 0 || length > 8 || csv.Length < busColumn + 2 + length ||
                    csv.Skip(busColumn + 2 + length).Any(cell => cell.Trim().StartsWith("FD", StringComparison.OrdinalIgnoreCase)))
                    return null;
                var payload = csv.Skip(busColumn + 2).Take(length).Select(cell => cell.Trim()).ToArray();
                if (payload.Any(cell => cell.Length != 2)) return null;
                return Create(time / 1000000, "can" + csv[busColumn].Trim(), address.ToString(extended ? "X8" : "X3"),
                    string.Join(" ", payload), length);
            }

            var m = Dump.Match(line.Trim());
            if (!m.Success) return null;
            time = fallbackTime;
            if (m.Groups[1].Success && !double.TryParse(m.Groups[1].Value, NumberStyles.Float, Invariant, out time))
                return null;
            return Create(time, m.Groups[2].Value, m.Groups[3].Value,
                m.Groups[4].Success ? m.Groups[4].Value : m.Groups[6].Value,
                m.Groups[5].Success ? int.Parse(m.Groups[5].Value) : -1);
        }
    }

    public sealed class Decoder
    {
        public int Start = 0, Length = 1, Shift, Bits;
        public double Scale = 1, Offset = 0;
        public bool Little, Signed;

        internal long? Raw(Frame frame)
        {
            if (frame.Data.Length < Start + Length) return null;
            long value = 0;
            for (int i = 0; i < Length; i++)
            {
                int index = Start + (Little ? Length - i - 1 : i);
                value = (value << 8) | frame.Data[index];
            }
            int width = Bits > 0 ? Bits : 8 * Length - Shift;
            value = (value >> Shift) & ((1L << width) - 1);
            if (Signed && (value & (1L << (width - 1))) != 0)
                value -= 1L << width;
            return value;
        }

        internal double? Read(Frame frame)
        {
            long? raw = Raw(frame);
            if (!raw.HasValue) return null;
            double physical = raw.Value * Scale + Offset;
            return double.IsInfinity(physical) || double.IsNaN(physical) ? (double?)null : physical;
        }

        public int Width { get { return Bits > 0 ? Bits : 8 * Length - Shift; } }
        public bool Valid()
        {
            return Start >= 0 && Length >= 1 && Length <= 4 && Start + Length <= 8 &&
                Shift >= 0 && Shift < Length * 8 && Bits >= 0 && Width >= 1 && Width <= Length * 8 - Shift &&
                !double.IsInfinity(Scale) && !double.IsNaN(Scale) && !double.IsInfinity(Offset) && !double.IsNaN(Offset) &&
                Math.Abs(Scale) <= double.MaxValue / (1L << 34) && Math.Abs(Offset) <= double.MaxValue / 4;
        }
    }

    interface AdapterLink : IDisposable
    {
        int Read(byte[] buffer, int count);
        void Write(string command);
        void DiscardInput();
    }

    sealed class SerialLink : AdapterLink
    {
        readonly SerialPort port;
        public SerialLink(string name, int baud)
        {
            port = new SerialPort(name, baud, Parity.None, 8, StopBits.One) {
                ReadTimeout = 200, WriteTimeout = 1000
            };
            try { port.Open(); }
            catch { port.Dispose(); throw; }
        }
        public int Read(byte[] buffer, int count) { return port.Read(buffer, 0, Math.Min(count, Math.Max(1, port.BytesToRead))); }
        public void Write(string command) { port.Write(command); }
        public void DiscardInput() { port.DiscardInBuffer(); }
        public void Dispose() { port.Dispose(); }
    }

    sealed class AdapterMonitor
    {
        readonly AdapterLink link;
        readonly byte[] single = new byte[1];
        public AdapterMonitor(AdapterLink link) { this.link = link; }
        static readonly string[] ElmSetup = {
            "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF0", "ATD1", "ATSP6", "ATCSM1"
        };

        public void Run(bool elm, int bitrate, CancellationToken token, Action<string> status, Action<Frame> receive)
        {
            using (link)
            {
                try
                {
                    if (elm)
                    {
                        // ATI synchronizes without asking an idle ELM to repeat its previous command.
                        link.DiscardInput();
                        Write("ATI\r");
                        WaitFor('>', token);
                        Write("ATI\r");
                        bool identified = false;
                        for (int attempt = 0; attempt < 3 && !identified; attempt++)
                        {
                            var reply = WaitFor('>', token);
                            identified = Regex.IsMatch(reply, @"ELM|OBD|STN|VLINK|\bv\d", RegexOptions.IgnoreCase);
                        }
                        if (!identified) throw new IOException("适配器没有返回可识别的 ELM 标识。");
                        foreach (string command in ElmSetup)
                        {
                            Write(command + "\r");
                            string reply = WaitFor('>', token);
                            if (!Regex.IsMatch(reply, @"(?:\A|[\r\n])\s*OK\s*\z", RegexOptions.IgnoreCase))
                                throw new IOException("适配器未确认 " + command + "（" + reply.Trim() + "）");
                        }
                        Write("ATMA\r");
                    }
                    else
                    {
                        // Closing an already closed Lawicel channel may return BEL.
                        Write("C\r");
                        ReadSlcanReply(token, false);
                        Write(bitrate == 125 ? "S4\r" : "S6\r");
                        ReadSlcanReply(token, true);
                        Write("L\r");
                        ReadSlcanReply(token, true);
                    }
                    string bus = bitrate == 125 ? "MS-CAN" : "HS-CAN";
                    status("正在只听 " + bus + " · 等待或接收帧");
                    var clock = Stopwatch.StartNew();
                    var line = new StringBuilder();
                    var bytes = new byte[4096];
                    while (!token.IsCancellationRequested)
                    {
                        int count;
                        try { count = link.Read(bytes, bytes.Length); }
                        catch (TimeoutException) { continue; }
                        if (count == 0) throw new IOException("适配器连接已断开。");
                        for (int index = 0; index < count; index++)
                        {
                            char ch = (char)bytes[index];
                            if (ch == '>' || ch == '\a')
                                throw new IOException("适配器停止监控 · " + line.ToString().Trim());
                            if (ch == '\r' || ch == '\n')
                            {
                                if (line.Length == 0) continue;
                                string row = line.ToString().Trim();
                                line.Clear();
                                if (elm && (row == "?" || row.Contains("ERROR") || row.Contains("BUFFER FULL") || row == "STOPPED"))
                                    throw new IOException("ELM 监控中断 · " + row + "。高速流量可改用 SLCAN。");
                                var frame = elm ? Frame.FromElm(row, bus, clock.Elapsed.TotalSeconds)
                                    : Frame.FromSlcan(row, bus, clock.Elapsed.TotalSeconds);
                                if (frame != null) receive(frame);
                            }
                            else if (line.Length < 512) line.Append(ch);
                        }
                    }
                }
                finally
                {
                    try { Write(elm ? "ATI\r" : "C\r"); }
                    catch (IOException) { }
                    catch (TimeoutException) { }
                    catch (InvalidOperationException) { }
                    catch (OperationCanceledException) { }
                    catch (System.Net.Sockets.SocketException) { }
                    catch (System.Runtime.InteropServices.COMException) { }
                }
            }
        }

        void Write(string command) { link.Write(command); }
        int ReadByte()
        {
            if (link.Read(single, 1) == 0) throw new IOException("适配器连接已断开。");
            return single[0];
        }

        string WaitFor(char delimiter, CancellationToken token)
        {
            var reply = new StringBuilder();
            var clock = Stopwatch.StartNew();
            while (clock.ElapsedMilliseconds < 2500)
            {
                token.ThrowIfCancellationRequested();
                try
                {
                    int next = ReadByte();
                    if (next == delimiter) return reply.ToString();
                    if (reply.Length < 512) reply.Append((char)next);
                }
                catch (TimeoutException) { }
            }
            throw new IOException("适配器无响应。请确认 COM 口、串口波特率和协议。");
        }

        void ReadSlcanReply(CancellationToken token, bool required)
        {
            var clock = Stopwatch.StartNew();
            while (clock.ElapsedMilliseconds < 1200)
            {
                token.ThrowIfCancellationRequested();
                try
                {
                    int next = ReadByte();
                    if (next == '\r') return;
                    if (next == '\a') break;
                }
                catch (TimeoutException) { }
            }
            if (required) throw new IOException("SLCAN 未确认命令。需要支持 L 只听模式且返回确认的固件。");
        }
    }

    sealed class FrameSeries
    {
        public readonly Queue<Frame> Recent = new Queue<Frame>();
        public readonly int[] Changed = new int[8];
        public readonly SortedSet<int> Lengths = new SortedSet<int>();
        public long Count;
        public Frame Last;
        public string Notes = "";
        public string Verdict = "待研究";
        public readonly List<string> Markers = new List<string>();
        public Decoder Decode = new Decoder();
        public bool HasPreset;
        public string Id { get { return Last.Id; } }
        public string Bus { get { return Last.Bus; } }

        public void Add(Frame frame)
        {
            if (Last != null)
                for (int i = 0; i < Math.Min(Last.Data.Length, frame.Data.Length); i++)
                    Changed[i] |= Last.Data[i] ^ frame.Data[i];
            Last = frame;
            Recent.Enqueue(frame);
            if (Recent.Count > 400) Recent.Dequeue();
            Lengths.Add(frame.Data.Length);
            Count++;
        }

        public double? Period()
        {
            var frames = Recent.ToArray();
            var intervals = new List<double>();
            for (int i = 1; i < frames.Length; i++)
                if (frames[i].Time > frames[i - 1].Time)
                    intervals.Add((frames[i].Time - frames[i - 1].Time) * 1000);
            if (intervals.Count == 0) return null;
            intervals.Sort();
            return intervals[intervals.Count / 2];
        }
    }
}
