using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace CanSignalLab
{
    static class Smoke
    {
        internal static void Check(bool value, string label)
        {
            if (!value) throw new Exception("Failed: " + label);
        }

        internal static int Run(string folder)
        {
            Directory.CreateDirectory(folder);
            string result = Path.Combine(folder, "result.txt");
            try
            {
                TestDecoders();
                TestAdapter();
                TestVehicleLibrary(folder);
                var app = new Application();
                var peer = new TestPeer();
                using (var client = new HttpClient(peer))
                {
                    var workspace = new Workspace(true, folder, client);
                    workspace.Show();
                    app.Dispatcher.BeginInvoke(new Action(() => workspace.SmokeWorkflow(folder, peer, message =>
                    {
                        File.WriteAllText(result, message);
                        app.Shutdown(message.StartsWith("PASS") ? 0 : 1);
                    })), DispatcherPriority.Normal);
                    return app.Run();
                }
            }
            catch (Exception ex)
            {
                File.WriteAllText(result, ex.ToString());
                return 1;
            }
        }

        internal static int CheckBluetooth(string file)
        {
            var results = new List<string>();
            foreach (bool ble in new[] { false, true })
            {
                string kind = ble ? "BLE" : "RFCOMM";
                try { results.Add(kind + " enumerated " + Bluetooth.Find(ble).Length + " device(s)."); }
                catch (Exception ex) { results.Add(kind + " error: " + ex.GetType().Name + " · " + ex.Message); }
                File.WriteAllLines(file, results);
            }
            return results.Any(x => x.Contains(" error:")) ? 1 : 0;
        }

        static void TestDecoders()
        {
            var rpm = Frame.FromElm("201 8 1F 40 00 00 27 10 00 80", "HS-CAN", 1);
            Check(rpm != null, "ELM 11-bit header and DLC");
            Check(new Decoder { Length = 2, Scale = 0.25 }.Read(rpm) == 2000, "RPM");
            var ect = Frame.FromSlcan("t42017D", "HS-CAN", 1);
            Check(ect != null && new Decoder { Offset = -40 }.Read(ect) == 85, "SLCAN ECT");
            var ext = Frame.FromSlcan("T18DAF1102FEFF008A", "can1", 2);
            Check(ext != null && ext.Id == "18DAF110" && ext.Data.Length == 2, "SLCAN extended timestamp");
            Check(new Decoder { Length = 2, Signed = true, Little = true }.Read(ext) == -2, "signed little-endian");
            Check(new Decoder { Shift = 2, Bits = 3 }.Read(ect) == 7, "bit slice");
            Check(Frame.FromElm("201 7 1F 40", "can0", 0) == null, "reject incorrect length");
            Check(Frame.FromLog("(2.5) can0 201#1F40", 0).Time == 2.5, "candump log");
            Check(Frame.FromLog("can0 201 [2] 1F 40", 2).Data.Length == 2, "candump display");
            Check(Frame.FromLog("can0 201 [0]", 2).Data.Length == 0, "candump zero length");
            Check(Frame.FromLog("can0 201##11F40", 0) == null, "reject CAN FD");
            Check(Frame.FromLog(rpm.Csv(), 0).Hex == rpm.Hex, "CSV roundtrip");
            Check(Frame.FromLog("2500000,00000201,false,Rx,1,2,1F,40,,,,,,,", 0).Time == 2.5, "SavvyCAN timestamp");
            Check(Frame.FromLog("0,18DAF110,true,1,2,FE,FF,,,,,,,", 0).Id == "18DAF110", "SavvyCAN legacy extended");
            Check(Frame.FromLog("1,can0,20000000,0,", 0) == null, "reject out of range address");
            Check(SignalAi.CompletionEndpoint("http://localhost:11434/v1").AbsolutePath == "/v1/chat/completions", "local endpoint");
            try { SignalAi.CompletionEndpoint("http://example.com/v1"); }
            catch (ArgumentException) { return; }
            throw new Exception("Accepted unencrypted remote endpoint");
        }

        static void TestAdapter()
        {
            var endpoint = new RfcommLink.SppEndpoint(0x00AABBCCDDEE).Serialize();
            Check(endpoint.Size == 30 && endpoint[0] == 32 && endpoint[2] == 0xEE && endpoint[7] == 0 &&
                endpoint[10] == 0x01 && endpoint[11] == 0x11 && endpoint[26] == 0, "Win32 SPP address layout");
            using (var stop = new CancellationTokenSource())
            {
                var peer = new AdapterFixture();
                var received = new List<Frame>();
                new AdapterMonitor(peer).Run(true, 500, stop.Token, notice => { }, frame =>
                {
                    received.Add(frame);
                    if (received.Count == 2) stop.Cancel();
                });
                Check(received.Count == 2 && received[0].Id == "201" && received[1].Data[0] == 0x7D,
                    "fragmented ELM stream uses shared capture parser");
                Check(peer.Commands.SequenceEqual(new[] { "ATI", "ATI", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF0", "ATD1", "ATSP6", "ATCSM1", "ATMA", "ATI" }),
                    "only adapter-local setup and silent monitor");
            }
        }

        static VehiclePreset FixtureVehicle()
        {
            var vehicle = new VehiclePreset { Name = "Mazda6 GH", Build = "MZR 2.5 · 模拟验证" };
            var frame = new ConfirmedFrame { Id = "201", Bus = "HS-CAN", Length = 8, Meaning = "动力数据" };
            frame.Signals.Add(new ConfirmedSignal { Name = "RPM", Meaning = "转速", Unit = "rpm", Evidence = "夹具参考 2000 rpm",
                VerifiedAt = DateTimeOffset.UtcNow.ToString("O"), Decoder = new Decoder { Length = 2, Scale = 0.25 } });
            frame.Signals.Add(new ConfirmedSignal { Name = "Status", Meaning = "运行状态", Evidence = "夹具 b7 bit 7", VerifiedAt = DateTimeOffset.UtcNow.ToString("O"),
                Decoder = new Decoder { Start = 7, Bits = 1, Shift = 7 }, Values = new Dictionary<string, string> { { "0", "等待" }, { "1", "运行" } } });
            vehicle.Frames.Add(frame);
            vehicle.Frames.Add(new ConfirmedFrame { Id = "201", Bus = "MS-CAN", Length = 8, Meaning = "转发数据" });
            vehicle.Frames.Add(new ConfirmedFrame { Id = "18DAF110", Bus = "HS-CAN", Length = 2, Meaning = "扩展地址样本" });
            return vehicle;
        }

        static void TestVehicleLibrary(string folder)
        {
            var vehicle = FixtureVehicle();
            string path = Path.Combine(folder, "test-presets-" + Guid.NewGuid().ToString("N") + ".json");
            var library = new ProfileLibrary(path);
            var stale = new ProfileLibrary(path);
            library.Save(vehicle);
            var loaded = new ProfileLibrary(path).Vehicles.Single();
            var rpm = loaded.Find("HS-CAN", "201").Signals[0];
            Check(loaded.Find("MS-CAN", "201").Meaning == "转发数据" && rpm.Decoder.Read(Frame.FromElm("201 2 1F 40", "HS-CAN", 0)) == 2000,
                "persistent profile and separate CAN buses");
            string dbc = ProfileLibrary.Dbc(loaded, "HS-CAN");
            Check(dbc.Contains("SG_ S01_RPM : 7|16@0+ (0.25,0)") && dbc.Contains("SG_ S02_Status : 63|1@0+") &&
                dbc.Contains("BO_ 2564485392 CAN_18DAF110") && dbc.Contains("VAL_ 513 S02_Status 0 \"等待\" 1 \"运行\";") &&
                !dbc.Contains("转发数据"), "DBC byte order, slicing, extended flag, enum, bus separation");
            string copy = Path.Combine(folder, "export-vehicle.json");
            ProfileLibrary.Export(copy, loaded);
            var imported = ProfileLibrary.Import(copy);
            Check(imported.Id != loaded.Id && imported.Find("HS-CAN", "201").Signals.Count == 2, "vehicle import/export roundtrip");
            loaded.Build = "已编辑";
            library.Save(loaded);
            Check(new ProfileLibrary(path).Vehicles.Single().Build == "已编辑", "atomic preset update");
            try { stale.Save(loaded); }
            catch (IOException) { return; }
            throw new Exception("A stale profile library overwrote a newer edit");
        }

        sealed class AdapterFixture : AdapterLink
        {
            readonly Queue<byte> queue = new Queue<byte>();
            internal readonly List<string> Commands = new List<string>();
            public void Write(string command)
            {
                Commands.Add(command.Trim());
                string response = command == "ATMA\r" ? "201 8 1F 40 00 00 00 00 00 80\r420 1 7D\r" :
                    command == "ATI\r" ? (Commands.Count == 1 ? "STOPPED\r>\r?\r>" : "ELM327 v1.4\r>") : "OK\r>";
                foreach (byte value in Encoding.ASCII.GetBytes(response)) queue.Enqueue(value);
            }
            public int Read(byte[] buffer, int count)
            {
                int length = Math.Min(Math.Min(queue.Count, count), 3);
                if (length == 0) throw new TimeoutException();
                for (int i = 0; i < length; i++) buffer[i] = queue.Dequeue();
                return length;
            }
            public void DiscardInput() { queue.Clear(); }
            public void Dispose() { }
        }

        internal sealed class TestPeer : HttpMessageHandler
        {
            public int Requests;
            public string Evidence;

            protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
            {
                Check(request.Method == HttpMethod.Post && request.RequestUri.AbsolutePath == "/v1/chat/completions", "AI request route");
                Evidence = await request.Content.ReadAsStringAsync();
                Interlocked.Increment(ref Requests);
                return new HttpResponseMessage(HttpStatusCode.OK) {
                    Content = new StringContent("{\"choices\":[{\"message\":{\"content\":\"待验证：b0–b1 可能是转速。\"}}]}", Encoding.UTF8, "application/json")
                };
            }
        }
    }

    sealed partial class Workspace
    {
        async Task WaitUntil(Func<bool> condition)
        {
            var watch = Stopwatch.StartNew();
            while (!condition())
            {
                if (watch.ElapsedMilliseconds > 8000)
                    throw new TimeoutException("Smoke workflow timed out · " + count + " frames · " +
                        rows.Count + " rows · " + grid.SelectedIndex + " selected · " + Get<TextBlock>("Status").Text);
                await Task.Delay(100);
            }
        }

        internal async void SmokeWorkflow(string folder, Smoke.TestPeer peer, Action<string> completed)
        {
            try
            {
                StartDemo();
                await WaitUntil(() => count > 60 && Selected != null);
                Smoke.Check(addresses.ContainsKey("HS-CAN/201") && addresses.ContainsKey("MS-CAN/201"), "identical ID on separate buses");
                grid.SelectedItem = addresses["HS-CAN/201"];
                Smoke.Check(Selected.Decode.Scale == 0.25, "display RPM preset");
                var vehicle = library.Vehicles.FirstOrDefault();
                if (vehicle == null)
                {
                    ExerciseForm("新建车型", () => EditVehicle(window, null), inputs =>
                    {
                        inputs[0].Text = "台架车型";
                        inputs[1].Text = "Smoke test";
                    });
                    ExerciseForm("保存已验证信号", SaveCurrentSignal, inputs =>
                    {
                        inputs[0].Text = "动力测试";
                        inputs[2].Text = "转速";
                        inputs[3].Text = "台架转速";
                        inputs[4].Text = "rpm";
                        inputs[9].Text = "模拟参考";
                    });
                    vehicle = new ProfileLibrary(Path.Combine(folder, "VehiclePresets.json")).Vehicles.Single();
                    Smoke.Check(vehicle.Name == "台架车型" && vehicle.Find("HS-CAN", "201").Signals.Count == 1, "operator forms persist vehicle and confirmed signal");
                }
                RefreshPresetLabels();
                grid.SelectedItem = addresses["HS-CAN/201"];
                Get<TabControl>("Tabs").SelectedIndex = 3;
                var shown = Get<DataGrid>("KnownSignals").Items.Cast<KnownReading>().Single();
                Smoke.Check(shown.Value.EndsWith(" rpm") && addresses["HS-CAN/201"].Meaning == "动力测试", "preset shown on live frames");
                Get<DataGrid>("KnownSignals").SelectedIndex = 0;
                UseKnownDecoder();
                Smoke.Check(Selected.Decode.Scale == 0.25, "confirmed signal reused for plot");
                Screenshot(Path.Combine(folder, "preset.png"));
                Get<TextBox>("Filter").Text = "420";
                Smoke.Check(rowsView.Cast<object>().Count() == 1, "ID filter");
                Get<TextBox>("Filter").Clear();
                grid.SelectedItem = addresses["HS-CAN/201"];
                Get<TextBox>("Notes").Text = "转速候选";
                Get<TextBox>("Marker").Text = "夹具基准 2000 rpm";
                AddMarker();
                Get<TextBox>("Vehicle").Text = "Mazda6 GH MZR 2.5";
                Get<TextBox>("Model").Text = "mock-model";
                Get<TabControl>("Tabs").SelectedIndex = 1;
                Get<CheckBox>("AutoAi").IsChecked = true;
                await WaitUntil(() => aiResults.ContainsKey("HS-CAN/201"));
                Smoke.Check(peer.Requests == 1 && peer.Evidence.Contains("2000 rpm") && peer.Evidence.Contains("0x201"), "live AI request includes markers");
                Smoke.Check(Get<TextBox>("AiText").Text.Contains("待验证"), "AI response visible");
                Get<CheckBox>("AutoAi").IsChecked = false;
                Screenshot(Path.Combine(folder, "ai.png"));
                Get<TabControl>("Tabs").SelectedIndex = 0;
                Screenshot(Path.Combine(folder, "capture.png"));
                StopInput();
                await WaitUntil(() => !running);
                string csv = Path.Combine(folder, "frames.csv");
                string notes = Path.Combine(folder, "notes.json");
                SaveFrames(csv);
                SaveNotes(notes);
                long imported = File.ReadLines(csv).LongCount() - 1;
                Smoke.Check(imported == count && File.ReadAllText(notes).Contains("转速候选"), "export raw frames and annotations");
                ReadLog(csv, false);
                await WaitUntil(() => !running);
                Smoke.Check(count == imported && addresses.Count == 4 && skipped == 0, "CSV import");
                ReadLog(csv, true);
                await WaitUntil(() => count >= 8 && running);
                Smoke.Check(count < imported, "real-time playback pacing");
                StopInput();
                await WaitUntil(() => !running);
                completed("PASS: adapter stream, profile persistence, DBC, live preset decoding, filter, notes, AI mock, CSV, and playback");
            }
            catch (Exception ex) { completed(ex.ToString()); }
        }

        static IEnumerable<DependencyObject> Descendants(DependencyObject element)
        {
            foreach (var child in LogicalTreeHelper.GetChildren(element).OfType<DependencyObject>())
            {
                yield return child;
                foreach (var nested in Descendants(child)) yield return nested;
            }
        }

        void ExerciseForm(string title, Action open, Action<TextBox[]> fill)
        {
            Exception error = null;
            bool handled = false;
            window.Dispatcher.BeginInvoke(new Action(() =>
            {
                var dialog = Application.Current.Windows.OfType<Window>().FirstOrDefault(w => w.Title.StartsWith(title));
                try
                {
                    if (dialog == null) throw new Exception("Cannot find dialog " + title);
                    var controls = Descendants(dialog).ToArray();
                    fill(controls.OfType<TextBox>().ToArray());
                    controls.OfType<Button>().Single(button => (string)button.Content == "保存").RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
                    handled = !dialog.IsVisible;
                    if (!handled) throw new Exception("Form did not accept inputs for " + title);
                }
                catch (Exception ex) { error = ex; if (dialog != null && dialog.IsVisible) dialog.Close(); }
            }), DispatcherPriority.ContextIdle);
            open();
            if (error != null) throw error;
            Smoke.Check(handled, "opened and saved " + title);
        }

        void Screenshot(string path)
        {
            window.UpdateLayout();
            var content = (FrameworkElement)window.Content;
            var margin = content.Margin;
            int width = (int)Math.Ceiling(content.ActualWidth + margin.Left + margin.Right);
            int height = (int)Math.Ceiling(content.ActualHeight + margin.Top + margin.Bottom);
            var visual = new DrawingVisual();
            using (var canvas = visual.RenderOpen())
            {
                canvas.DrawRectangle(window.Background, null, new Rect(0, 0, width, height));
                var brush = new VisualBrush(content) {
                    ViewboxUnits = BrushMappingMode.Absolute,
                    Viewbox = new Rect(0, 0, content.ActualWidth, content.ActualHeight)
                };
                canvas.DrawRectangle(brush, null, new Rect(margin.Left, margin.Top, content.ActualWidth, content.ActualHeight));
            }
            var image = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
            image.Render(visual);
            var encoder = new PngBitmapEncoder();
            encoder.Frames.Add(BitmapFrame.Create(image));
            using (var file = File.Create(path)) encoder.Save(file);
        }
    }
}
