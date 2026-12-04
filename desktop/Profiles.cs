using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

namespace CanSignalLab
{
    public sealed class VehiclePreset
    {
        public string Id = Guid.NewGuid().ToString("N");
        public string Name = "", Build = "";
        public List<ConfirmedFrame> Frames = new List<ConfirmedFrame>();
        public string Label { get { return Name + (string.IsNullOrWhiteSpace(Build) ? "" : " · " + Build); } }
        public ConfirmedFrame Find(string bus, string id)
        {
            return Frames.FirstOrDefault(frame => frame.Bus == bus && frame.Id == id);
        }
    }

    public sealed class ConfirmedFrame
    {
        public string Bus = "", Id = "", Meaning = "";
        public int Length;
        public List<ConfirmedSignal> Signals = new List<ConfirmedSignal>();
        public string Label { get { return Bus + " / 0x" + Id + " · " + Meaning; } }
    }

    public sealed class ConfirmedSignal
    {
        public string Name = "", Meaning = "", Unit = "", Evidence = "", VerifiedAt = "";
        public Decoder Decoder = new Decoder();
        public Dictionary<string, string> Values = new Dictionary<string, string>();
        public string Algorithm
        {
            get
            {
                var d = Decoder;
                string bytes = "b" + d.Start + (d.Length == 1 ? "" : "–b" + (d.Start + d.Length - 1));
                return bytes + " " + (d.Little ? "小端" : "大端") + " · 右移 " + d.Shift +
                    " · " + d.Width + " 位" + (d.Signed ? "有符号" : "无符号") + " · raw × " +
                    Number(d.Scale) + (d.Offset < 0 ? " − " : " + ") + Number(Math.Abs(d.Offset));
            }
        }
        public static string Number(double value) { return value.ToString("R", Frame.Invariant); }
    }

    sealed class ProfileLibrary
    {
        readonly string path;
        string baseline;
        internal static readonly UTF8Encoding Utf8 = new UTF8Encoding(false, true);
        public List<VehiclePreset> Vehicles { get; private set; }

        internal ProfileLibrary(string path)
        {
            this.path = path;
            baseline = File.Exists(path) ? ReadFile(path) : null;
            Vehicles = baseline == null ? new List<VehiclePreset>() : ReadLibrary(baseline);
        }

        static JavaScriptSerializer Serializer() { return new JavaScriptSerializer { MaxJsonLength = 12000000 }; }
        internal static string Json(object value) { return Serializer().Serialize(value); }
        internal static T Copy<T>(T value) { return Serializer().Deserialize<T>(Json(value)); }
        internal static string ReadFile(string file)
        {
            if (new FileInfo(file).Length > 12000000) throw new InvalidDataException("车型文件超过 12 MB。");
            return File.ReadAllText(file, Utf8);
        }

        sealed class LibraryData
        {
            public int schema = 1;
            public List<VehiclePreset> vehicles;
        }

        static List<VehiclePreset> ReadLibrary(string json)
        {
            try
            {
                var value = Serializer().Deserialize<LibraryData>(json);
                if (value == null || value.schema != 1 || value.vehicles == null)
                    throw new InvalidDataException("无法识别车型库格式。");
                foreach (var vehicle in value.vehicles) Validate(vehicle);
                if (value.vehicles.GroupBy(x => x.Id).Any(group => group.Count() > 1))
                    throw new InvalidDataException("车型库存在重复的车型 ID。");
                return value.vehicles;
            }
            catch (ArgumentException ex) { throw new InvalidDataException("车型库 JSON 无法读取。", ex); }
            catch (InvalidOperationException ex) { throw new InvalidDataException("车型库 JSON 无法读取。", ex); }
        }

        internal static VehiclePreset Import(string file)
        {
            var incoming = ReadLibrary(ReadFile(file));
            if (incoming.Count != 1) throw new InvalidDataException("请选择「导出车型」生成的单车型 JSON。");
            var vehicle = incoming[0];
            vehicle.Id = Guid.NewGuid().ToString("N");
            return vehicle;
        }
        internal static void Export(string destination, VehiclePreset vehicle)
        {
            File.WriteAllText(destination, Json(new LibraryData { vehicles = new List<VehiclePreset> { vehicle } }), Utf8);
        }

        internal void Save(VehiclePreset vehicle)
        {
            Validate(vehicle);
            var next = Vehicles.Select(existing => existing.Id == vehicle.Id ? vehicle : existing).ToList();
            if (!next.Any(item => item.Id == vehicle.Id)) next.Add(vehicle);
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            string json = Json(new LibraryData { vehicles = next });
            using (var editLock = new FileStream(path + ".lock", FileMode.OpenOrCreate, FileAccess.Write, FileShare.None))
            {
                string actual = File.Exists(path) ? ReadFile(path) : null;
                if (actual != baseline) throw new IOException("车型库已被另一个窗口改动。重新打开程序后再保存。");
                string staging = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
                try
                {
                    File.WriteAllText(staging, json, Utf8);
                    if (File.Exists(path)) File.Replace(staging, path, null);
                    else File.Move(staging, path);
                }
                finally { if (File.Exists(staging)) File.Delete(staging); }
            }
            baseline = json;
            Vehicles = next;
        }

        static void Need(bool test, string message)
        {
            if (!test) throw new InvalidDataException(message);
        }
        static bool Text(string value, int limit, bool required = false)
        {
            return value != null && value.Length <= limit && (!required || !string.IsNullOrWhiteSpace(value));
        }
        internal static void Validate(VehiclePreset profile)
        {
            Guid unused;
            Need(profile != null && Guid.TryParseExact(profile.Id, "N", out unused) && Text(profile.Name, 80, true) &&
                Text(profile.Build, 160) && profile.Frames != null, "请填写车型名称并检查车型档案格式。");
            var keys = new HashSet<string>();
            foreach (var frame in profile.Frames)
            {
                Need(frame != null && Text(frame.Bus, 40, true) && Text(frame.Id, 8, true) &&
                    frame.Id == frame.Id.ToUpperInvariant() && Frame.Create(0, frame.Bus, frame.Id, "") != null &&
                    Text(frame.Meaning, 200, true) && frame.Length >= 0 && frame.Length <= 8 &&
                    frame.Signals != null && keys.Add(frame.Bus + "/" + frame.Id), "报文格式有误或通道与 ID 重复。");
                var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                foreach (var signal in frame.Signals)
                {
                    Need(signal != null && Text(signal.Name, 80, true) && Text(signal.Unit, 32) &&
                        Text(signal.Meaning, 400, true) && Text(signal.Evidence, 1200, true) &&
                        Text(signal.VerifiedAt, 50, true) && signal.Decoder != null && signal.Decoder.Valid() &&
                        signal.Decoder.Start + signal.Decoder.Length <= frame.Length &&
                        signal.Values != null && signal.Values.Count <= 48 && names.Add(signal.Name),
                        "信号名称、含义、算法或验证依据无效，或该 CAN ID 下存在重名信号。");
                    var d = signal.Decoder;
                    long limit = 1L << (d.Width - (d.Signed ? 1 : 0));
                    foreach (var value in signal.Values)
                    {
                        long raw;
                        Need(long.TryParse(value.Key, NumberStyles.AllowLeadingSign, Frame.Invariant, out raw) &&
                            raw.ToString(Frame.Invariant) == value.Key && raw >= (d.Signed ? -limit : 0) && raw < limit &&
                            Text(value.Value, 80, true), "枚举值须为该位宽能表示的原始整数。");
                    }
                }
            }
        }

        internal static string Dbc(VehiclePreset profile, string bus)
        {
            Validate(profile);
            var output = new StringBuilder("VERSION \"CAN Signal Lab\"\n\nNS_ :\n    CM_\n    VAL_\n\nBS_:\n\nBU_: ECU Dashboard\n\n");
            var comments = new StringBuilder();
            comments.AppendLine("CM_ \"" + Escape(profile.Label + " / " + bus) + "\";");
            foreach (var frame in profile.Frames.Where(x => x.Bus == bus).OrderBy(x => x.Id))
            {
                uint id = uint.Parse(frame.Id, NumberStyles.HexNumber, Frame.Invariant);
                if (frame.Id.Length == 8) id |= 0x80000000;
                output.AppendFormat(Frame.Invariant, "BO_ {0} CAN_{1}: {2} ECU\n", id, frame.Id, frame.Length);
                comments.AppendFormat(Frame.Invariant, "CM_ BO_ {0} \"{1}\";\n", id, Escape(frame.Meaning));
                int index = 0;
                foreach (var signal in frame.Signals)
                {
                    var d = signal.Decoder;
                    string token = Regex.Replace(signal.Name, "[^0-9a-zA-Z_]", "_").Trim('_');
                    string name = "S" + (++index).ToString("D2", Frame.Invariant) + (token.Length == 0 ? "" : "_" + token);
                    int top = d.Shift + d.Width - 1;
                    int start = d.Little ? d.Start * 8 + d.Shift : (d.Start + d.Length - 1 - top / 8) * 8 + top % 8;
                    double maxRaw = (1L << (d.Width - (d.Signed ? 1 : 0))) - 1;
                    double minRaw = d.Signed ? -maxRaw - 1 : 0;
                    double a = minRaw * d.Scale + d.Offset, b = maxRaw * d.Scale + d.Offset;
                    output.AppendFormat(Frame.Invariant, " SG_ {0} : {1}|{2}@{3}{4} ({5},{6}) [{7}|{8}] \"{9}\" Dashboard\n",
                        name, start, d.Width, d.Little ? 1 : 0, d.Signed ? '-' : '+',
                        ConfirmedSignal.Number(d.Scale), ConfirmedSignal.Number(d.Offset), ConfirmedSignal.Number(Math.Min(a, b)),
                        ConfirmedSignal.Number(Math.Max(a, b)), Escape(signal.Unit));
                    comments.AppendFormat(Frame.Invariant, "CM_ SG_ {0} {1} \"{2}\";\n", id, name,
                        Escape(signal.Name + " · " + signal.Meaning + " · " + signal.Evidence));
                    if (signal.Values.Count != 0)
                    {
                        comments.AppendFormat(Frame.Invariant, "VAL_ {0} {1}", id, name);
                        foreach (var pair in signal.Values.OrderBy(x => long.Parse(x.Key, Frame.Invariant)))
                            comments.Append(" " + pair.Key + " \"" + Escape(pair.Value) + "\"");
                        comments.AppendLine(";");
                    }
                }
                output.AppendLine();
            }
            return output.Append(comments).ToString();
        }
        static string Escape(string text)
        {
            return text.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\r", " ").Replace("\n", " ");
        }
    }
}
