using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Ports;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Data;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Shapes;
using System.Windows.Threading;
using Microsoft.Win32;
using Path = System.IO.Path;

namespace CanSignalLab
{
    public sealed class FrameRow : INotifyPropertyChanged
    {
        internal readonly FrameSeries Series = new FrameSeries();
        public string Id { get { return "0x" + Series.Id; } }
        public string Bus { get { return Series.Bus; } }
        public long Count { get { return Series.Count; } }
        public string Hex { get { return Series.Last.Hex.Replace(" ", ""); } }
        public string Meaning { get; internal set; }
        public double? Period { get; private set; }
        public event PropertyChangedEventHandler PropertyChanged;
        internal void Refresh()
        {
            var period = Series.Period();
            Period = period.HasValue ? (double?)Math.Round(period.Value, 1) : null;
            if (PropertyChanged != null) PropertyChanged(this, new PropertyChangedEventArgs(""));
        }
    }

    sealed partial class Workspace
    {
        readonly Window window;
        readonly DataGrid grid;
        readonly Canvas plot;
        readonly ObservableCollection<FrameRow> rows = new ObservableCollection<FrameRow>();
        readonly Dictionary<string, FrameRow> addresses = new Dictionary<string, FrameRow>();
        readonly HashSet<FrameRow> dirty = new HashSet<FrameRow>();
        readonly Dictionary<string, string> aiResults = new Dictionary<string, string>();
        readonly Dictionary<string, long> aiSeen = new Dictionary<string, long>();
        readonly ICollectionView rowsView;
        readonly DispatcherTimer timer;
        readonly string logFolder;
        readonly bool smoke;
        readonly HttpClient testAiClient;
        readonly CultureInfo format = Frame.Invariant;
        BlockingCollection<Frame> inbox;
        CancellationTokenSource inputStop, aiStop;
        Task inputTask;
        StreamWriter log;
        string logPath, source = "", confirmedEndpoint = "", sourceProblem = "";
        bool keepLog, loading, notesDirty, ended, running, aiBusy;
        long count, dropped, skipped;
        DateTime lastUpdate, lastAi;
        BluetoothChoice bluetoothChoice;
        bool findingBluetooth;

        public Workspace(bool smoke, string smokeFolder, HttpClient testAiClient = null)
        {
            this.smoke = smoke;
            this.testAiClient = testAiClient;
            logFolder = smoke ? smokeFolder : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "CANSignalLab", "Captures");
            using (var reader = new StreamReader(typeof(Workspace).Assembly.GetManifestResourceStream("CanSignalLab.Main.xaml")))
                window = (Window)XamlReader.Parse(reader.ReadToEnd());
            grid = Get<DataGrid>("Frames");
            plot = Get<Canvas>("Plot");
            rowsView = CollectionViewSource.GetDefaultView(rows);
            rowsView.Filter = MatchesFilter;
            grid.ItemsSource = rowsView;
            Get<ComboBox>("ByteStart").ItemsSource = Enumerable.Range(0, 8)
                .Select(i => new ComboBoxItem { Content = i.ToString(format) }).ToArray();
            Get<ComboBox>("ByteStart").SelectedIndex = 0;
            Get<ComboBox>("ByteCount").ItemsSource = Enumerable.Range(1, 4)
                .Select(i => new ComboBoxItem { Content = i.ToString(format) }).ToArray();
            Get<ComboBox>("ByteCount").SelectedIndex = 0;
            Get<TextBox>("Marker").MaxLength = 180;
            Get<TextBox>("Notes").MaxLength = 6000;
            Get<TextBox>("Vehicle").MaxLength = 250;
            Click("Ports", RefreshPorts);
            Click("BluetoothPick", ChooseBluetooth);
            Click("Start", StartSerial);
            Click("Stop", StopInput);
            Click("Demo", StartDemo);
            Click("Import", () => SelectLog(false));
            Click("Replay", () => SelectLog(true));
            Click("ExportFrames", ExportFrames);
            Click("ExportNotes", ExportNotes);
            Click("AddMarker", AddMarker);
            Click("AskAi", () => RequestAi(false));
            Get<ComboBox>("Adapter").SelectionChanged += (s, e) => { bluetoothChoice = null; UpdateControls(); };
            Get<ComboBox>("BusRate").SelectionChanged += (s, e) => UpdateControls();
            Get<TextBox>("Filter").TextChanged += (s, e) => rowsView.Refresh();
            grid.SelectionChanged += (s, e) => SelectFrame();
            foreach (string name in new[] { "ByteStart", "ByteCount", "Endian" })
                Get<ComboBox>(name).SelectionChanged += (s, e) => ChangeDecoder();
            Get<CheckBox>("Signed").Click += (s, e) => ChangeDecoder();
            foreach (string name in new[] { "Scale", "Offset", "BitShift", "BitCount" })
                Get<TextBox>(name).TextChanged += (s, e) => ChangeDecoder();
            Get<TextBox>("Notes").TextChanged += (s, e) => SaveNote();
            Get<ComboBox>("Verdict").SelectionChanged += (s, e) => SaveNote();
            Get<CheckBox>("AutoAi").Checked += (s, e) => EnableAutoAi();
            Get<CheckBox>("AutoAi").Unchecked += (s, e) => { if (aiStop != null) aiStop.Cancel(); };
            Get<TextBox>("Endpoint").TextChanged += (s, e) => ResetAiConsent();
            plot.SizeChanged += (s, e) => ShowPlot();
            SetupProfiles();
            window.Closing += Close;
            timer = new DispatcherTimer(DispatcherPriority.Background) { Interval = TimeSpan.FromMilliseconds(90) };
            timer.Tick += (s, e) => Tick();
            timer.Start();
            RefreshPorts();
            UpdateControls();
        }

        T Get<T>(string name) where T : class { return (T)window.FindName(name); }
        void Click(string name, Action action) { Get<Button>(name).Click += (s, e) => action(); }
        void Status(string text) { Get<TextBlock>("Status").Text = text; }
        void AiStatus(string text) { Get<TextBlock>("AiStatus").Text = text; }
        FrameSeries Selected { get { var row = grid.SelectedItem as FrameRow; return row == null ? null : row.Series; } }
        string SelectedKey { get { return Selected == null ? null : Selected.Last.Key; } }
        static bool IsFin(double value) { return !double.IsInfinity(value) && !double.IsNaN(value); }
        string Number(double value) { return value.ToString("0.###", format); }
        bool MatchesFilter(object item)
        {
            var row = (FrameRow)item;
            string filter = Get<TextBox>("Filter").Text.Trim();
            return row.Id.IndexOf(filter, StringComparison.OrdinalIgnoreCase) >= 0 ||
                row.Bus.IndexOf(filter, StringComparison.OrdinalIgnoreCase) >= 0 ||
                (row.Meaning ?? "").IndexOf(filter, StringComparison.OrdinalIgnoreCase) >= 0;
        }

        void RefreshPorts()
        {
            var control = Get<ComboBox>("Port");
            string previous = control.Text;
            try
            {
                control.ItemsSource = SerialPort.GetPortNames().OrderBy(name => name).ToArray();
                if (!string.IsNullOrWhiteSpace(previous)) control.Text = previous;
                else control.SelectedIndex = 0;
            }
            catch (SystemException ex) { Status("串口枚举失败 · " + ex.Message); }
        }

        void UpdateControls()
        {
            int kind = Get<ComboBox>("Adapter").SelectedIndex;
            bool serial = kind < 2;
            if (kind != 1) Get<ComboBox>("BusRate").SelectedIndex = 0;
            Get<ComboBox>("BusRate").IsEnabled = kind == 1 && !running;
            foreach (string name in new[] { "Port", "Baud" })
                Get<ComboBox>(name).Visibility = serial ? Visibility.Visible : Visibility.Collapsed;
            Get<Button>("Ports").Visibility = serial ? Visibility.Visible : Visibility.Collapsed;
            var picker = Get<Button>("BluetoothPick");
            picker.Visibility = serial ? Visibility.Collapsed : Visibility.Visible;
            picker.IsEnabled = !running && !findingBluetooth;
            picker.Content = findingBluetooth ? "正在查找…" : bluetoothChoice == null ? "选择蓝牙设备" : bluetoothChoice.Name;
            foreach (string name in new[] { "Adapter", "Port", "Baud" }) Get<ComboBox>(name).IsEnabled = !running;
            foreach (string name in new[] { "Start", "Demo", "Import", "Replay", "Ports" }) Get<Button>(name).IsEnabled = !running;
            Get<Button>("Stop").IsEnabled = running && !ended;
            Get<Button>("ExportFrames").IsEnabled = count > 0 && logPath != null && File.Exists(logPath);
            Get<Button>("ExportNotes").IsEnabled = count > 0;
        }

        void StartSerial()
        {
            int kind = Get<ComboBox>("Adapter").SelectedIndex;
            if (kind >= 2)
            {
                var device = bluetoothChoice;
                if (device == null) { ChooseBluetooth(); return; }
                StartMonitor(device.Ble ? "BLE 只听" : "经典蓝牙只听", true, 500,
                    token => device.Ble ? (AdapterLink)new BleLink(device, token) : new RfcommLink(device, token));
                return;
            }
            var portName = Get<ComboBox>("Port").Text.Trim().ToUpperInvariant();
            int baud;
            if (!Regex.IsMatch(portName, @"\ACOM[1-9][0-9]*\z") ||
                !int.TryParse(Get<ComboBox>("Baud").Text, out baud) || baud < 1200 || baud > 3000000)
            {
                Status("请选择有效的 COM 口，并填写适配器的串口波特率。");
                return;
            }
            int bitrate = Get<ComboBox>("BusRate").SelectedIndex == 0 ? 500 : 125;
            StartMonitor("串口只听", kind == 0, bitrate, token => new SerialLink(portName, baud));
        }

        void StartMonitor(string label, bool elm, int bitrate, Func<CancellationToken, AdapterLink> open)
        {
            BeginInput(label, true, (token, enqueue) =>
            {
                new AdapterMonitor(open(token)).Run(elm, bitrate, token,
                    message => window.Dispatcher.BeginInvoke(new Action(() => { if (!token.IsCancellationRequested) Status(message); })),
                    frame => { if (!enqueue.TryAdd(frame)) Interlocked.Increment(ref dropped); });
            });
        }

        async void ChooseBluetooth()
        {
            if (findingBluetooth || running) return;
            int kind = Get<ComboBox>("Adapter").SelectedIndex;
            if (kind < 2) return;
            findingBluetooth = true;
            UpdateControls();
            try
            {
                var choices = await Task.Run(() => Bluetooth.Find(kind == 3));
                if (kind != Get<ComboBox>("Adapter").SelectedIndex || running) return;
                if (choices.Length == 0)
                {
                    Status(kind == 2 ? "未发现已配对的经典蓝牙设备。请先在 Windows 蓝牙设置配对。" :
                        "未发现 BLE 设备。请检查电脑蓝牙、适配器供电，并让设备进入可发现状态。");
                    return;
                }
                var picked = ChooseItem(window, "选择 OBD 适配器", "选择对应的蓝牙 ELM327。", choices.Cast<object>());
                if (picked != null) { bluetoothChoice = (BluetoothChoice)picked; Status("已选择 " + bluetoothChoice.Name + " · 点击「开始只听」连接"); }
            }
            catch (Exception ex) { Status("蓝牙枚举失败 · " + ex.Message); }
            finally { findingBluetooth = false; UpdateControls(); }
        }

        void StartDemo()
        {
            BeginInput("模拟 Mazda 遥测", false, (token, enqueue) =>
            {
                for (int tick = 0; !token.IsCancellationRequested; tick++)
                {
                    double time = tick * 0.04;
                    int rpm = 720 + (int)(Math.Pow(Math.Sin(time * 0.65), 2) * 2050);
                    int raw = rpm * 4;
                    double temp = 22 + 65 * (1.0 - Math.Exp(-time / 14));
                    int speed = 10000 + Math.Max(0, rpm - 900) * 3;
                    string payload = string.Format("{0:X4} {1:X4} {2:X4} {3:X2} 80", raw, rpm * 2, speed, Math.Max(0, (rpm - 720) / 13));
                    enqueue.Add(Frame.Create(time, "HS-CAN", "201", payload), token);
                    if (tick % 3 == 0)
                        enqueue.Add(Frame.Create(time, "HS-CAN", "420", ((int)temp + 40).ToString("X2") + " 00 00 00 00 00 00 00"), token);
                    if (tick % 4 == 0)
                        enqueue.Add(Frame.Create(time, "HS-CAN", "231", tick % 200 < 100 ? "01 00 64 00 00 00 C0 00" : "11 00 64 00 00 00 80 00"), token);
                    if (tick % 5 == 0)
                        enqueue.Add(Frame.Create(time, "MS-CAN", "201", payload), token);
                    token.WaitHandle.WaitOne(40);
                }
            });
        }

        void SelectLog(bool replay)
        {
            var dialog = new OpenFileDialog { Filter = "CAN 日志 (*.csv;*.log;*.txt)|*.csv;*.log;*.txt|所有文件|*.*",
                Title = replay ? "选择按时间回放的日志" : "选择要导入的日志", InitialDirectory = Directory.Exists(logFolder) ? logFolder : "" };
            if (dialog.ShowDialog(window) == true) ReadLog(dialog.FileName, replay);
        }

        void ReadLog(string file, bool replay)
        {
            BeginInput(replay ? "日志实时回放" : "导入日志", false, (token, enqueue) =>
            {
                long index = 0;
                double? firstTime = null;
                var clock = Stopwatch.StartNew();
                foreach (string line in File.ReadLines(file))
                {
                    token.ThrowIfCancellationRequested();
                    string trimmed = line.Trim();
                    if (trimmed.Length == 0 || trimmed == Frame.CsvHeader ||
                        trimmed.StartsWith("Time Stamp,ID,Extended,", StringComparison.OrdinalIgnoreCase)) continue;
                    Frame frame = Frame.FromLog(line, index * 0.01);
                    index++;
                    if (frame == null) { Interlocked.Increment(ref skipped); continue; }
                    if (replay)
                    {
                        if (!firstTime.HasValue) firstTime = frame.Time;
                        double due = frame.Time - firstTime.Value;
                        while (due > clock.Elapsed.TotalSeconds)
                        {
                            int delay = (int)Math.Min(100, Math.Ceiling((due - clock.Elapsed.TotalSeconds) * 1000));
                            if (token.WaitHandle.WaitOne(Math.Max(1, delay))) token.ThrowIfCancellationRequested();
                        }
                    }
                    enqueue.Add(frame, token);
                }
            });
        }

        bool ResolveUnsavedNotes()
        {
            if (!notesDirty || smoke) return true;
            var answer = MessageBox.Show(window, "当前采集有未导出的笔记。是否导出？", "信号笔记", MessageBoxButton.YesNoCancel, MessageBoxImage.Question);
            if (answer == MessageBoxResult.Cancel) return false;
            if (answer == MessageBoxResult.Yes) ExportNotes();
            return answer == MessageBoxResult.No || !notesDirty;
        }

        void BeginInput(string label, bool persist, Action<CancellationToken, BlockingCollection<Frame>> worker)
        {
            if (running || !ResolveUnsavedNotes()) return;
            string nextLog;
            StreamWriter nextWriter;
            try
            {
                Directory.CreateDirectory(logFolder);
                nextLog = Path.Combine(logFolder, (persist ? "Capture-" : ".scratch-") +
                    DateTime.Now.ToString("yyyyMMdd-HHmmss-fff") + "-" + Guid.NewGuid().ToString("N").Substring(0, 5) + ".csv");
                nextWriter = new StreamWriter(new FileStream(nextLog, FileMode.CreateNew, FileAccess.Write, FileShare.Read), new UTF8Encoding(false));
                nextWriter.WriteLine(Frame.CsvHeader);
            }
            catch (Exception ex)
            {
                if (!IsFileError(ex)) throw;
                Status("无法创建抓包日志 · " + ex.Message);
                return;
            }
            CloseLog();
            if (aiStop != null) aiStop.Cancel();
            Get<CheckBox>("AutoAi").IsChecked = false;
            addresses.Clear();
            rows.Clear();
            busAliases.Clear();
            dirty.Clear();
            aiResults.Clear();
            aiSeen.Clear();
            Get<TextBox>("Filter").Clear();
            count = dropped = skipped = 0;
            notesDirty = false;
            running = true;
            ended = false;
            sourceProblem = "";
            source = label;
            keepLog = persist;
            logPath = nextLog;
            log = nextWriter;
            inbox = new BlockingCollection<Frame>(12000);
            inputStop = new CancellationTokenSource();
            var token = inputStop.Token;
            var queue = inbox;
            Status(label + " · 正在启动");
            UpdateControls();
            inputTask = Task.Run(() =>
            {
                string issue = "";
                try { worker(token, queue); }
                catch (Exception ex) { if (!token.IsCancellationRequested) issue = ex.Message; }
                finally
                {
                    string completedIssue = issue;
                    window.Dispatcher.BeginInvoke(new Action(() =>
                    {
                        if (string.IsNullOrEmpty(sourceProblem)) sourceProblem = completedIssue;
                        ended = true;
                        UpdateControls();
                    }));
                }
            });
        }

        void StopInput()
        {
            if (!running || ended) return;
            inputStop.Cancel();
            Get<Button>("Stop").IsEnabled = false;
            Status("正在停止，保留已接收的帧…");
        }

        void CloseLog()
        {
            FlushAndCloseWriter();
            if (logPath != null && !keepLog)
                try { File.Delete(logPath); }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            logPath = null;
        }

        void FlushAndCloseWriter()
        {
            if (log == null) return;
            try { log.Dispose(); }
            catch (Exception ex) { if (!IsFileError(ex)) throw; LogError(ex); }
            finally { log = null; }
        }

        static bool IsFileError(Exception ex) { return ex is IOException || ex is UnauthorizedAccessException; }

        void LogError(Exception ex)
        {
            sourceProblem = "写入日志失败，磁盘可能只保留部分帧 · " + ex.Message;
            if (running) inputStop.Cancel();
            Status(sourceProblem);
        }

        void Tick()
        {
            if (inbox != null)
            {
                Frame frame;
                var budget = Stopwatch.StartNew();
                while (budget.ElapsedMilliseconds < 23 && inbox.TryTake(out frame))
                {
                    try { if (log != null) log.WriteLine(frame.Csv()); }
                    catch (Exception ex)
                    {
                        if (!IsFileError(ex)) throw;
                        LogError(ex);
                        FlushAndCloseWriter();
                    }
                    FrameRow row;
                    if (!addresses.TryGetValue(frame.Key, out row))
                    {
                        row = new FrameRow();
                        row.Series.Add(frame);
                        var definition = FindMessage(row.Series);
                        row.Meaning = definition == null ? "" : definition.Meaning;
                        addresses.Add(frame.Key, row);
                        rows.Add(row);
                    }
                    else row.Series.Add(frame);
                    dirty.Add(row);
                    count++;
                    if (count == 1 && !keepLog && !ended) Status(source + " · 正在读取帧");
                }
                if (ended && inbox.Count == 0)
                {
                    running = false;
                    inbox.Dispose();
                    inbox = null;
                    inputStop.Dispose();
                    inputStop = null;
                    FlushAndCloseWriter();
                    Status(sourceProblem.Length > 0 ? sourceProblem :
                        count == 0 ? source + " · 未读取到有效数据帧" :
                        keepLog ? source + " · 已保存 " + Path.GetFileName(logPath) : source + " · 已结束");
                    UpdateControls();
                }
            }
            var now = DateTime.UtcNow;
            if ((now - lastUpdate).TotalMilliseconds >= 450)
            {
                lastUpdate = now;
                if (dirty.Count != 0)
                {
                    foreach (var row in dirty) row.Refresh();
                    dirty.Clear();
                    if (grid.SelectedItem == null && rowsView.Cast<object>().Any())
                        grid.SelectedIndex = 0;
                    ShowFrame();
                    UpdateControls();
                    try { if (log != null) log.Flush(); }
                    catch (Exception ex)
                    {
                        if (!IsFileError(ex)) throw;
                        LogError(ex);
                        FlushAndCloseWriter();
                    }
                }
                Get<TextBlock>("Counters").Text = string.Format("{0:N0} 帧   ·   {1:N0} ID   ·   未解析 {2:N0}   ·   队列丢弃 {3:N0}",
                    count, addresses.Count, Interlocked.Read(ref skipped), Interlocked.Read(ref dropped));
            }
            if (running && !ended && Get<CheckBox>("AutoAi").IsChecked == true && !aiBusy &&
                (now - lastAi).TotalSeconds >= 12) RequestAi(true);
        }

        void SelectFrame()
        {
            var series = Selected;
            if (series != null && !series.HasPreset)
            {
                series.HasPreset = true;
                if (series.Id == "201") series.Decode = new Decoder { Length = 2, Scale = 0.25 };
                if (series.Id == "420") series.Decode = new Decoder { Offset = -40 };
            }
            loading = true;
            var decoder = series == null ? new Decoder() : series.Decode;
            Get<ComboBox>("ByteStart").SelectedIndex = decoder.Start;
            Get<ComboBox>("ByteCount").SelectedIndex = decoder.Length - 1;
            Get<ComboBox>("Endian").SelectedIndex = decoder.Little ? 1 : 0;
            Get<CheckBox>("Signed").IsChecked = decoder.Signed;
            Get<TextBox>("Scale").Text = decoder.Scale.ToString("G", format);
            Get<TextBox>("Offset").Text = decoder.Offset.ToString("G", format);
            Get<TextBox>("BitShift").Text = decoder.Shift.ToString(format);
            Get<TextBox>("BitCount").Text = decoder.Bits == 0 ? "" : decoder.Bits.ToString(format);
            Get<TextBox>("Notes").Text = series == null ? "" : series.Notes;
            Get<ComboBox>("Verdict").SelectedIndex = series == null ? 0 : Array.IndexOf(new[] { "待研究", "有假设", "已验证" }, series.Verdict);
            Get<TextBox>("Marker").Clear();
            loading = false;
            ShowMarkers();
            ShowAi();
            ShowKnownSignals();
            ShowFrame();
        }

        void ShowFrame()
        {
            var series = Selected;
            Get<TextBlock>("FrameTitle").Text = series == null ? "请选择一条 CAN ID" : "0x" + series.Id + "   ·   " + series.Bus;
            Get<TextBlock>("FrameInfo").Text = series == null ? "" : string.Format("{0} 位 ID   ·   DLC {1}",
                series.Id.Length == 3 ? 11 : 29, string.Join("/", series.Lengths));
            Get<TextBlock>("Bits").Text = series == null ? "" : "变化位掩码（每字节）  " +
                string.Join("   ", series.Changed.Take(series.Lengths.Max).Select((mask, i) => "b" + i + "=" + mask.ToString("X2")));
            var samples = Get<TextBox>("RawSamples");
            if (!samples.IsKeyboardFocusWithin)
                samples.Text = series == null ? "" : string.Join(Environment.NewLine,
                    series.Recent.Reverse().Take(35).Select(x => string.Format(format, "{0,15:0.000000}   [{1}]   {2}", x.Time, x.Data.Length, x.Hex)));
            ShowKnownSignals();
            ShowPlot();
        }

        void ChangeDecoder()
        {
            if (loading || Selected == null) return;
            var series = Selected;
            int start = Get<ComboBox>("ByteStart").SelectedIndex;
            int len = Get<ComboBox>("ByteCount").SelectedIndex + 1;
            double scale, offset;
            int shift, bits = 0;
            string bitInput = Get<TextBox>("BitCount").Text.Trim();
            if (start < 0 || len < 1 || start + len > 8 ||
                !double.TryParse(Get<TextBox>("Scale").Text, NumberStyles.Float, format, out scale) ||
                !double.TryParse(Get<TextBox>("Offset").Text, NumberStyles.Float, format, out offset) ||
                !int.TryParse(Get<TextBox>("BitShift").Text, out shift) || shift < 0 || shift >= len * 8 ||
                (bitInput.Length != 0 && (!int.TryParse(bitInput, out bits) || bits < 1 || bits > len * 8 - shift)) ||
                !IsFin(scale) || !IsFin(offset))
            {
                Get<TextBlock>("DecodeInfo").Text = "字段范围或数值无效，曲线仍使用上次有效参数。";
                return;
            }
            series.Decode = new Decoder { Start = start, Length = len, Scale = scale, Offset = offset, Shift = shift, Bits = bits,
                Little = Get<ComboBox>("Endian").SelectedIndex == 1, Signed = Get<CheckBox>("Signed").IsChecked == true };
            if (!string.IsNullOrWhiteSpace(series.Notes) || series.Markers.Count > 0 || series.Verdict != "待研究") notesDirty = true;
            ShowPlot();
        }

        static readonly Brush PlotLine = new SolidColorBrush(Color.FromRgb(91, 223, 199));
        static readonly Brush PlotGrid = new SolidColorBrush(Color.FromRgb(39, 62, 87));
        static readonly Brush PlotText = new SolidColorBrush(Color.FromRgb(165, 181, 203));

        void Label(string text, double left, double top)
        {
            var label = new TextBlock { Text = text, Foreground = PlotText, FontSize = 11 };
            Canvas.SetLeft(label, left);
            Canvas.SetTop(label, top);
            plot.Children.Add(label);
        }

        void ShowPlot()
        {
            plot.Children.Clear();
            var series = Selected;
            var info = Get<TextBlock>("DecodeInfo");
            info.Text = "";
            double width = plot.ActualWidth, height = plot.ActualHeight;
            if (width < 180 || height < 42) return;
            if (series == null)
            {
                Label("选中一条 CAN ID 查看数值曲线", 18, 12);
                return;
            }
            var known = FindMessage(series);
            var savedSignal = known == null ? null : known.Signals.FirstOrDefault(signal => SameDecoder(signal.Decoder, series.Decode));
            string preset = savedSignal != null ? "   ·   " + savedSignal.Name + " " + savedSignal.Unit + "（已验证）" :
                series.Id == "201" && SameDecoder(series.Decode, new Decoder { Length = 2, Scale = 0.25 }) ? "   ·   Mazda 转速候选" :
                series.Id == "420" && SameDecoder(series.Decode, new Decoder { Offset = -40 }) ? "   ·   Mazda 水温候选" : "";
            var samples = series.Recent.Select(frame => new { frame.Time, Value = series.Decode.Read(frame) })
                .Where(x => x.Value.HasValue).OrderBy(x => x.Time).ToArray();
            if (samples.Length == 0)
            {
                Label("当前帧长度不足以读取所选字段", 18, 12);
                return;
            }
            double min = samples.Min(x => x.Value.Value), max = samples.Max(x => x.Value.Value);
            double first = samples[0].Time, last = samples[samples.Length - 1].Time;
            info.Text = "最新 " + Number(samples[samples.Length - 1].Value.Value) + "   ·   范围 " +
                Number(min) + " – " + Number(max) + "   ·   " + samples.Length + " 样本" + preset;
            double left = 59, top = 14, span = width - left - 17, depth = height - top - 20;
            for (int i = 0; i < 3; i++)
            {
                double y = top + i * depth / 2;
                plot.Children.Add(new Line { X1 = left, X2 = left + span, Y1 = y, Y2 = y, Stroke = PlotGrid });
            }
            Label(max.ToString("G4", format), 7, top - 7);
            if (min != max) Label(min.ToString("G4", format), 7, top + depth - 7);
            Label("−" + Number(last - first) + " s", left, height - 17);
            Label("现在", width - 35, height - 17);
            var points = new PointCollection();
            double normalizer = Math.Max(Math.Max(Math.Abs(min), Math.Abs(max)), 1);
            double low = min / normalizer, high = max / normalizer;
            foreach (var sample in samples)
            {
                double x = last > first ? (sample.Time - first) / (last - first) : 1;
                double y = high > low ? (sample.Value.Value / normalizer - low) / (high - low) : 0.5;
                points.Add(new Point(left + x * span, top + (1 - y) * depth));
            }
            plot.Children.Add(new Polyline { Points = points, Stroke = PlotLine, StrokeThickness = 1.8 });
            var dot = new Ellipse { Width = 5, Height = 5, Fill = PlotLine };
            Canvas.SetLeft(dot, points[points.Count - 1].X - 2.5);
            Canvas.SetTop(dot, points[points.Count - 1].Y - 2.5);
            plot.Children.Add(dot);
        }

        static bool SameDecoder(Decoder a, Decoder b)
        {
            return a.Start == b.Start && a.Length == b.Length && a.Shift == b.Shift && a.Width == b.Width &&
                a.Signed == b.Signed && a.Little == b.Little && a.Scale == b.Scale && a.Offset == b.Offset;
        }

        void SaveNote()
        {
            if (loading || Selected == null) return;
            Selected.Notes = Get<TextBox>("Notes").Text;
            var item = Get<ComboBox>("Verdict").SelectedItem as ComboBoxItem;
            if (item != null) Selected.Verdict = item.Content.ToString();
            notesDirty = true;
        }

        void AddMarker()
        {
            var series = Selected;
            var input = Get<TextBox>("Marker");
            if (series == null || string.IsNullOrWhiteSpace(input.Text)) return;
            series.Markers.Add(Number(series.Last.Time) + " s | " + input.Text.Trim() + " | " + series.Last.Hex);
            input.Clear();
            notesDirty = true;
            ShowMarkers();
        }

        void ShowMarkers()
        {
            Get<TextBox>("Markers").Text = Selected == null || Selected.Markers.Count == 0
                ? "标记会记录参考值、帧时间和原始载荷。"
                : string.Join(Environment.NewLine, Selected.Markers.AsEnumerable().Reverse());
        }

        void ResetAiConsent()
        {
            Get<CheckBox>("AutoAi").IsChecked = false;
            if (aiStop != null) aiStop.Cancel();
            confirmedEndpoint = "";
        }

        bool AiSetup(bool confirm, out Uri endpoint, out string model, out string key)
        {
            endpoint = null;
            model = Get<TextBox>("Model").Text.Trim();
            key = Get<PasswordBox>("ApiKey").Password;
            try { endpoint = SignalAi.CompletionEndpoint(Get<TextBox>("Endpoint").Text); }
            catch (ArgumentException ex) { AiStatus(ex.Message); return false; }
            if (model.Length == 0) { AiStatus("请填写服务上已安装或可用的模型名。"); return false; }
            if (endpoint.Host == "api.openai.com" && string.IsNullOrWhiteSpace(key))
                key = Environment.GetEnvironmentVariable("OPENAI_API_KEY") ?? "";
            if (endpoint.Host == "api.openai.com" && string.IsNullOrWhiteSpace(key))
            {
                AiStatus("请填入 API 密钥，或配置 OPENAI_API_KEY。");
                return false;
            }
            if (!endpoint.IsLoopback && confirmedEndpoint != endpoint.AbsoluteUri)
            {
                if (!confirm) return false;
                if (MessageBox.Show(window, "此服务会收到所选 ID 的统计、最多 16 个载荷样本和相关笔记。请确认这些内容可发送给 " +
                    endpoint.Host + "。", "使用远程 AI", MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK)
                    return false;
                confirmedEndpoint = endpoint.AbsoluteUri;
            }
            return true;
        }

        void EnableAutoAi()
        {
            Uri endpoint;
            string model, key;
            if (!AiSetup(true, out endpoint, out model, out key))
            {
                Get<CheckBox>("AutoAi").IsChecked = false;
                return;
            }
            AiStatus("采集或回放期间，每 12 秒检查所选 ID 的新数据");
            lastAi = DateTime.MinValue;
        }

        async void RequestAi(bool automatic)
        {
            var series = Selected;
            if (series == null || aiBusy)
            {
                if (!automatic && series == null) AiStatus("先在左侧选中一条 CAN ID。");
                return;
            }
            string frameKey = series.Last.Key;
            long sent;
            if (automatic && aiSeen.TryGetValue(frameKey, out sent) && series.Count == sent) return;
            lastAi = DateTime.UtcNow;
            Uri endpoint;
            string model, key;
            if (!AiSetup(!automatic, out endpoint, out model, out key)) return;
            string context = Get<TextBox>("Vehicle").Text.Trim();
            if (context.Length == 0 && ActiveVehicle != null) context = ActiveVehicle.Label;
            string evidence = SignalAi.Evidence(series, context, source);
            long sampleCount = series.Count;
            aiSeen[frameKey] = sampleCount;
            aiBusy = true;
            aiStop = new CancellationTokenSource();
            aiStop.CancelAfter(TimeSpan.FromSeconds(55));
            Get<Button>("AskAi").IsEnabled = false;
            AiStatus("正在分析 0x" + series.Id + "…");
            try
            {
                string response = await SignalAi.Analyze(endpoint, model, key, evidence, aiStop.Token, testAiClient);
                if (!aiStop.IsCancellationRequested)
                {
                    aiResults[frameKey] = "AI 假设 · " + model + " · 帧数 " + sampleCount + Environment.NewLine + Environment.NewLine + response;
                    ShowAi();
                    AiStatus("分析完成 · 0x" + series.Id);
                }
            }
            catch (OperationCanceledException) { AiStatus("分析已取消或超时"); }
            catch (Exception ex) { AiStatus("AI 请求失败 · " + ex.Message); }
            finally
            {
                aiStop.Dispose();
                aiStop = null;
                aiBusy = false;
                Get<Button>("AskAi").IsEnabled = true;
            }
        }

        void ShowAi()
        {
            string saved;
            Get<TextBox>("AiText").Text = SelectedKey != null && aiResults.TryGetValue(SelectedKey, out saved) ? saved : "";
        }

        void ExportFrames()
        {
            if (count == 0 || logPath == null) return;
            var dialog = new SaveFileDialog { Filter = "CAN CSV 日志|*.csv", FileName = "CAN-frames.csv", DefaultExt = ".csv" };
            if (dialog.ShowDialog(window) != true) return;
            try { SaveFrames(dialog.FileName); Status("已导出原始帧 · " + Path.GetFileName(dialog.FileName)); }
            catch (Exception ex) { if (!IsFileError(ex)) throw; Status("导出失败 · " + ex.Message); }
        }

        void SaveFrames(string destination)
        {
            if (string.Equals(Path.GetFullPath(destination), Path.GetFullPath(logPath), StringComparison.OrdinalIgnoreCase))
                throw new IOException("请选择与原始采集文件不同的文件名。");
            if (log != null) log.Flush();
            using (var sourceFile = new FileStream(logPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
            using (var targetFile = new FileStream(destination, FileMode.Create, FileAccess.Write, FileShare.None))
                sourceFile.CopyTo(targetFile);
        }

        void ExportNotes()
        {
            var dialog = new SaveFileDialog { Filter = "信号笔记 JSON|*.json", FileName = "CAN-notes.json", DefaultExt = ".json" };
            if (dialog.ShowDialog(window) != true) return;
            try { SaveNotes(dialog.FileName); Status("已导出信号笔记 · " + Path.GetFileName(dialog.FileName)); }
            catch (Exception ex) { if (!IsFileError(ex)) throw; Status("导出失败 · " + ex.Message); }
        }

        void SaveNotes(string destination)
        {
            var entries = rows.Select(row => row.Series).Select(series =>
            {
                string ai;
                aiResults.TryGetValue(series.Last.Key, out ai);
                return new { channel = series.Bus, can_id = "0x" + series.Id, length = series.Lengths,
                    period_ms = series.Period(), frames = series.Count, state = series.Verdict, decoder = series.Decode,
                    note = series.Notes, markers = series.Markers, ai_hypothesis = ai };
            }).ToArray();
            var json = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
            File.WriteAllText(destination, json.Serialize(new { source, vehicle = Get<TextBox>("Vehicle").Text, entries }), new UTF8Encoding(false));
            notesDirty = false;
        }

        void Close(object sender, CancelEventArgs e)
        {
            if (!ResolveUnsavedNotes()) { e.Cancel = true; return; }
            timer.Stop();
            if (aiStop != null) aiStop.Cancel();
            if (inputStop != null)
            {
                inputStop.Cancel();
                if (inputTask != null) inputTask.Wait(3000);
            }
            if (inbox != null && log != null)
            {
                Frame frame;
                try { while (inbox.TryTake(out frame)) log.WriteLine(frame.Csv()); }
                catch (Exception ex) { if (!IsFileError(ex)) throw; LogError(ex); }
            }
            CloseLog();
        }

        public void Show() { window.Show(); }

        [STAThread]
        static int Main(string[] args)
        {
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            if (args.Length == 2 && args[0] == "--smoke") return Smoke.Run(args[1]);
            if (args.Length == 2 && args[0] == "--bluetooth-check") return Smoke.CheckBluetooth(args[1]);
            try
            {
                var app = new Application();
                var workspace = new Workspace(false, null);
                workspace.Show();
                return app.Run();
            }
            catch (Exception ex)
            {
                MessageBox.Show("启动失败 · " + ex.Message, "CAN Signal Lab");
                return 1;
            }
        }
    }
}
