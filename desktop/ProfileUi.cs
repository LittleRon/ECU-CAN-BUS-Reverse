using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Microsoft.Win32;

namespace CanSignalLab
{
    public sealed class KnownReading
    {
        internal ConfirmedSignal Signal;
        public string Name { get { return Signal.Name; } }
        public string Raw { get; internal set; }
        public string Value { get; internal set; }
        public string Meaning { get; internal set; }
    }

    sealed partial class Workspace
    {
        ProfileLibrary library;
        readonly Dictionary<string, string> busAliases = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        VehiclePreset ActiveVehicle { get { return Get<ComboBox>("VehiclePreset").SelectedItem as VehiclePreset; } }

        void SetupProfiles()
        {
            Get<ComboBox>("VehiclePreset").DisplayMemberPath = "Label";
            Click("OpenLibrary", OpenLibrary);
            Click("SaveConfirmed", SaveCurrentSignal);
            Click("MapBus", MapCurrentBus);
            Get<DataGrid>("KnownSignals").SelectionChanged += (s, e) => ShowSignalFormula();
            Get<DataGrid>("KnownSignals").MouseDoubleClick += (s, e) =>
            {
                if (e.OriginalSource is DependencyObject &&
                    ItemsControl.ContainerFromElement(Get<DataGrid>("KnownSignals"), (DependencyObject)e.OriginalSource) is DataGridRow)
                    UseKnownDecoder();
            };
            try
            {
                string folder = smoke ? logFolder : Path.GetDirectoryName(logFolder);
                library = new ProfileLibrary(Path.Combine(folder, "VehiclePresets.json"));
                ReloadProfilePicker(null);
            }
            catch (Exception ex) { Status("无法打开车型库 · " + ex.Message); }
            Get<ComboBox>("VehiclePreset").SelectionChanged += (s, e) =>
            {
                busAliases.Clear();
                RefreshPresetLabels();
            };
            RefreshPresetLabels();
        }

        void ReloadProfilePicker(string key)
        {
            var picker = Get<ComboBox>("VehiclePreset");
            picker.ItemsSource = library.Vehicles.OrderBy(vehicle => vehicle.Label).ToList();
            picker.SelectedItem = library.Vehicles.FirstOrDefault(vehicle => vehicle.Id == key);
            if (picker.SelectedIndex < 0 && picker.Items.Count > 0) picker.SelectedIndex = 0;
        }

        string LogicalBus(string bus)
        {
            string adjusted;
            return busAliases.TryGetValue(bus, out adjusted) ? adjusted : bus;
        }

        ConfirmedFrame FindMessage(FrameSeries series)
        {
            var profile = ActiveVehicle;
            return profile == null || series == null ? null : profile.Find(LogicalBus(series.Bus), series.Id);
        }

        void RefreshPresetLabels()
        {
            foreach (var row in rows)
            {
                var found = FindMessage(row.Series);
                row.Meaning = found == null ? "" : found.Meaning;
                row.Refresh();
            }
            rowsView.Refresh();
            ShowKnownSignals();
        }

        void MapCurrentBus()
        {
            var selected = Selected;
            var profile = ActiveVehicle;
            if (selected == null || profile == null) return;
            var choices = profile.Frames.Select(frame => frame.Bus).Concat(new[] { selected.Bus }).Distinct().OrderBy(x => x);
            var destination = ChooseItem(window, "映射采集通道", "将当前会话的 " + selected.Bus + " 对应到车型库中的通道。",
                choices.Cast<object>());
            if (destination == null) return;
            busAliases[selected.Bus] = destination.ToString();
            RefreshPresetLabels();
        }

        void ShowKnownSignals()
        {
            var series = Selected;
            var profile = ActiveVehicle;
            var frame = FindMessage(series);
            Get<Button>("SaveConfirmed").IsEnabled = series != null && library != null;
            Get<Button>("MapBus").IsEnabled = series != null && profile != null && profile.Frames.Count > 0;
            Get<TextBlock>("PresetStatus").Text = profile == null ? "先选择或创建车型" :
                frame == null ? "这个通道和 ID 尚无报文定义" :
                frame.Meaning + " · " + frame.Signals.Count + " 条已验证";
            var table = Get<DataGrid>("KnownSignals");
            var selected = table.SelectedItem as KnownReading;
            var values = new List<KnownReading>();
            if (frame != null)
                foreach (var signal in frame.Signals)
                {
                    long? raw = signal.Decoder.Raw(series.Last);
                    double? physical = signal.Decoder.Read(series.Last);
                    string enumLabel;
                    string meaning = raw.HasValue && signal.Values.TryGetValue(raw.Value.ToString(format), out enumLabel)
                        ? enumLabel : signal.Meaning;
                    values.Add(new KnownReading { Signal = signal, Meaning = meaning,
                        Raw = raw.HasValue ? raw.Value.ToString(format) : "—", Value = physical.HasValue ?
                        physical.Value.ToString("G8", format) + (signal.Unit.Length > 0 ? " " + signal.Unit : "") : "字段未出现" });
                }
            table.ItemsSource = values;
            if (selected != null) table.SelectedItem = values.FirstOrDefault(entry => entry.Name == selected.Name);
            if (table.SelectedIndex < 0 && values.Count > 0) table.SelectedIndex = 0;
            ShowSignalFormula();
        }

        void ShowSignalFormula()
        {
            var entry = Get<DataGrid>("KnownSignals").SelectedItem as KnownReading;
            var text = Get<TextBlock>("KnownSignalFormula");
            text.Text = entry == null ? "" : entry.Signal.Name + " · " + entry.Signal.Algorithm;
            text.ToolTip = entry == null ? null : entry.Signal.Evidence;
        }

        void UseKnownDecoder()
        {
            var entry = Get<DataGrid>("KnownSignals").SelectedItem as KnownReading;
            if (entry == null || Selected == null) return;
            Selected.Decode = ProfileLibrary.Copy(entry.Signal.Decoder);
            SelectFrame();
        }

        bool SaveProfile(VehiclePreset work, Window owner)
        {
            string active = ActiveVehicle == null ? null : ActiveVehicle.Id;
            var aliases = new Dictionary<string, string>(busAliases);
            try
            {
                library.Save(work);
                ReloadProfilePicker(active ?? work.Id);
                foreach (var alias in aliases) busAliases[alias.Key] = alias.Value;
                RefreshPresetLabels();
                return true;
            }
            catch (Exception ex) { MessageBox.Show(owner, ex.Message, "保存车型库", MessageBoxButton.OK, MessageBoxImage.Warning); return false; }
        }

        VehiclePreset EditVehicle(Window owner, VehiclePreset model)
        {
            var draft = model == null ? new VehiclePreset() : ProfileLibrary.Copy(model);
            var labels = new[] { "车型名称", "年款、市场、发动机、变速箱或 PCM 标定" };
            bool saved = EditFields(owner, model == null ? "新建车型" : "编辑车型",
                labels, new[] { draft.Name, draft.Build }, values =>
                {
                    draft.Name = values[0].Trim();
                    draft.Build = values[1].Trim();
                    ProfileLibrary.Validate(draft);
                    return true;
                });
            return saved && SaveProfile(draft, owner) ? draft : null;
        }

        void SaveCurrentSignal()
        {
            var series = Selected;
            if (series == null || library == null) return;
            var current = ActiveVehicle;
            if (current == null) current = EditVehicle(window, null);
            if (current == null) return;
            var work = ProfileLibrary.Copy(current);
            string bus = LogicalBus(series.Bus);
            var frame = work.Find(bus, series.Id);
            if (frame == null)
            {
                frame = new ConfirmedFrame { Bus = bus, Id = series.Id, Length = series.Lengths.Max };
                work.Frames.Add(frame);
            }
            string reference = string.Join("\n", new[] { series.Notes }
                .Concat(series.Markers.Skip(Math.Max(0, series.Markers.Count - 3))).Where(x => x.Length > 0));
            if (reference.Length > 1200) reference = reference.Substring(0, 1200);
            var seed = new ConfirmedSignal { Decoder = ProfileLibrary.Copy(series.Decode), Evidence = reference };
            if (EditSignal(window, work, frame, null, seed) && SaveProfile(work, window))
                Status("已保存至 " + work.Label + " · 0x" + frame.Id);
        }

        static Dictionary<string, string> ParseChoices(string value)
        {
            var map = new Dictionary<string, string>();
            foreach (var line in value.Split('\n').Select(x => x.Trim()).Where(x => x.Length > 0))
            {
                int separator = line.IndexOf('=');
                long integer;
                if (separator < 1 || !long.TryParse(line.Substring(0, separator).Trim(), NumberStyles.Integer, Frame.Invariant, out integer) ||
                    string.IsNullOrWhiteSpace(line.Substring(separator + 1)))
                    throw new InvalidDataException("每行填写一个原始十进制整数和含义，例如 1=已踩下。");
                string key = integer.ToString(Frame.Invariant);
                if (map.ContainsKey(key)) throw new InvalidDataException("枚举含义中有重复的整数。");
                map.Add(key, line.Substring(separator + 1).Trim());
            }
            return map;
        }

        static bool EditSignal(Window owner, VehiclePreset vehicle, ConfirmedFrame frame, ConfirmedSignal existing, ConfirmedSignal seed)
        {
            var initial = existing ?? seed;
            var d = initial.Decoder;
            return EditFields(owner, "保存已验证信号 · " + frame.Bus + " / 0x" + frame.Id, new[] {
                "报文含义", "报文长度 DLC（字节）", "信号名称", "工程含义", "单位（可空）",
                "起始字节, 字节数, 右移, 位宽（0 为剩余位）", "端序, 符号（BE/LE, U/S）", "比例, 偏移",
                "原始整数=含义（每行一个，可空）", "验证依据（工况、独立参考、样本）"
            }, new[] { frame.Meaning, frame.Length.ToString(Frame.Invariant), initial.Name, initial.Meaning, initial.Unit,
                string.Join(", ", d.Start, d.Length, d.Shift, d.Bits), (d.Little ? "LE" : "BE") + ", " + (d.Signed ? "S" : "U"),
                ConfirmedSignal.Number(d.Scale) + ", " + ConfirmedSignal.Number(d.Offset),
                string.Join("\n", initial.Values.Select(x => x.Key + "=" + x.Value)), initial.Evidence
            }, values =>
            {
                int dlc, start, length, shift, bits;
                double scale, offset;
                var layout = values[5].Split(',');
                var mode = values[6].ToUpperInvariant().Split(',').Select(v => v.Trim()).ToArray();
                var coefficients = values[7].Split(',');
                if (!int.TryParse(values[1], out dlc) || layout.Length != 4 || !int.TryParse(layout[0], out start) ||
                    !int.TryParse(layout[1], out length) || !int.TryParse(layout[2], out shift) || !int.TryParse(layout[3], out bits) ||
                    mode.Length != 2 || (mode[0] != "BE" && mode[0] != "LE") || (mode[1] != "S" && mode[1] != "U") ||
                    coefficients.Length != 2 || !double.TryParse(coefficients[0], NumberStyles.Float, Frame.Invariant, out scale) ||
                    !double.TryParse(coefficients[1], NumberStyles.Float, Frame.Invariant, out offset))
                    throw new InvalidDataException("请按标签格式填入合法的位布局、端序和比例参数。");
                var edit = new ConfirmedSignal { Name = values[2].Trim(), Meaning = values[3].Trim(), Unit = values[4].Trim(),
                    Evidence = values[9].Trim(), VerifiedAt = DateTimeOffset.UtcNow.ToString("O"),
                    Decoder = new Decoder { Start = start, Length = length, Shift = shift, Bits = bits,
                        Little = mode[0] == "LE", Signed = mode[1] == "S", Scale = scale, Offset = offset },
                    Values = ParseChoices(values[8]) };
                string beforeMeaning = frame.Meaning;
                int beforeLength = frame.Length, index = existing == null ? frame.Signals.Count : frame.Signals.IndexOf(existing);
                frame.Meaning = values[0].Trim();
                frame.Length = dlc;
                if (existing == null) frame.Signals.Add(edit);
                else frame.Signals[index] = edit;
                try { ProfileLibrary.Validate(vehicle); }
                catch
                {
                    frame.Meaning = beforeMeaning;
                    frame.Length = beforeLength;
                    if (existing == null) frame.Signals.RemoveAt(index);
                    else frame.Signals[index] = existing;
                    throw;
                }
                return true;
            }, 8, 9);
        }

        void OpenLibrary()
        {
            if (library == null) { Status("车型库未打开。检查应用数据目录后重启程序。"); return; }
            var dialog = NewDialog(window, "车型库", 945, 620);
            var root = new DockPanel { Margin = new Thickness(20) };
            dialog.Content = root;
            var heading = new StackPanel { Margin = new Thickness(0, 0, 0, 12) };
            heading.Children.Add(new TextBlock { Text = "车型信号库", FontSize = 25, FontWeight = FontWeights.SemiBold });
            heading.Children.Add(new TextBlock { Text = "选择车型，再浏览每个通道的报文和已验证信号。", Margin = new Thickness(0, 4, 0, 8) });
            DockPanel.SetDock(heading, Dock.Top);
            root.Children.Add(heading);
            var actions = new WrapPanel();
            heading.Children.Add(actions);
            var profiles = new ComboBox { Width = 245, DisplayMemberPath = "Label", Margin = new Thickness(0, 0, 8, 4) };
            actions.Children.Add(profiles);

            var columns = new Grid();
            for (int i = 0; i < 3; i++) columns.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(i == 2 ? 1.6 : 1, GridUnitType.Star) });
            root.Children.Add(columns);
            var frames = new ListBox { DisplayMemberPath = "Label" };
            var signals = new ListBox { DisplayMemberPath = "Name" };
            var details = new TextBox { IsReadOnly = true, Padding = new Thickness(9), TextWrapping = TextWrapping.Wrap, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
            LibraryColumn(columns, 0, "报文", frames);
            LibraryColumn(columns, 1, "已验证信号", signals);
            var detailColumn = LibraryColumn(columns, 2, "解释与计算", details);
            var edits = new WrapPanel { Margin = new Thickness(0, 6, 0, 0) };
            DockPanel.SetDock(edits, Dock.Bottom);
            detailColumn.Children.Insert(1, edits);

            Action refreshDetail = () =>
            {
                var selectedFrame = frames.SelectedItem as ConfirmedFrame;
                var signal = signals.SelectedItem as ConfirmedSignal;
                if (selectedFrame == null) { details.Text = "这个车型还没有报文。可在采集界面保存当前算法，也可在这里新建报文。"; return; }
                details.Text = selectedFrame.Label + Environment.NewLine + "DLC " + selectedFrame.Length +
                    (signal == null ? "" : "\n\n" + signal.Name + "\n" + signal.Meaning + "\n\n" + signal.Algorithm +
                        (signal.Unit.Length > 0 ? "\n单位  " + signal.Unit : "") +
                        (signal.Values.Count > 0 ? "\n\n原始值含义\n" + string.Join("\n", signal.Values.Select(x => x.Key + " = " + x.Value)) : "") +
                        "\n\n验证依据\n" + signal.Evidence + "\n\n验证时间（UTC）\n" + signal.VerifiedAt);
            };
            frames.SelectionChanged += (s, e) =>
            {
                var item = frames.SelectedItem as ConfirmedFrame;
                signals.ItemsSource = item == null ? null : item.Signals;
                if (signals.Items.Count > 0) signals.SelectedIndex = 0;
                refreshDetail();
            };
            signals.SelectionChanged += (s, e) => refreshDetail();
            profiles.SelectionChanged += (s, e) =>
            {
                var item = profiles.SelectedItem as VehiclePreset;
                frames.ItemsSource = item == null ? null : item.Frames.OrderBy(frame => frame.Label).ToArray();
                if (frames.Items.Count > 0) frames.SelectedIndex = 0;
                refreshDetail();
            };
            Action<string, string> refresh = (id, key) =>
            {
                profiles.ItemsSource = library.Vehicles.OrderBy(vehicle => vehicle.Label).ToList();
                profiles.SelectedItem = library.Vehicles.FirstOrDefault(vehicle => vehicle.Id == id);
                if (profiles.SelectedIndex < 0 && profiles.Items.Count > 0) profiles.SelectedIndex = 0;
                if (key != null)
                {
                    var match = frames.Items.Cast<ConfirmedFrame>().FirstOrDefault(x => x.Bus + "/" + x.Id == key);
                    if (match != null) frames.SelectedItem = match;
                }
                refreshDetail();
            };
            AddButton(actions, "新建车型", () => { var saved = EditVehicle(dialog, null); if (saved != null) refresh(saved.Id, null); });
            AddButton(actions, "编辑车型", () =>
            {
                var selected = profiles.SelectedItem as VehiclePreset;
                if (selected != null) { var saved = EditVehicle(dialog, selected); if (saved != null) refresh(saved.Id, null); }
            });
            AddButton(actions, "导入车型", () =>
            {
                var file = new OpenFileDialog { Filter = "车型 JSON|*.json" };
                if (file.ShowDialog(dialog) != true) return;
                try { var imported = ProfileLibrary.Import(file.FileName); if (SaveProfile(imported, dialog)) refresh(imported.Id, null); }
                catch (Exception ex) { MessageBox.Show(dialog, ex.Message, "导入车型"); }
            });
            AddButton(actions, "导出车型", () => ExportPreset(dialog, profiles.SelectedItem as VehiclePreset, false));
            AddButton(actions, "导出 DBC", () => ExportPreset(dialog, profiles.SelectedItem as VehiclePreset, true));
            AddButton(edits, "新建报文", () => EditMessage(dialog, profiles, frames, refresh, true));
            AddButton(edits, "编辑报文", () => EditMessage(dialog, profiles, frames, refresh, false));
            foreach (string action in new[] { "新增信号", "编辑信号", "移除信号" })
            {
                string task = action;
                AddButton(edits, task, () => ManageSignal(dialog, profiles, frames, signals, refresh, task));
            }
            AddButton(edits, "用作当前车型", () =>
            {
                var selected = profiles.SelectedItem as VehiclePreset;
                if (selected != null) Get<ComboBox>("VehiclePreset").SelectedItem = selected;
                dialog.Close();
            });
            refresh(ActiveVehicle == null ? null : ActiveVehicle.Id, null);
            dialog.ShowDialog();
        }

        void EditMessage(Window owner, ComboBox profiles, ListBox frames, Action<string, string> refresh, bool create)
        {
            var selected = profiles.SelectedItem as VehiclePreset;
            var row = frames.SelectedItem as ConfirmedFrame;
            if (selected == null || (!create && row == null)) return;
            var work = ProfileLibrary.Copy(selected);
            var frame = create ? new ConfirmedFrame { Bus = "HS-CAN", Length = 8 } : work.Find(row.Bus, row.Id);
            if (create) work.Frames.Add(frame);
            bool accepted = EditFields(owner, create ? "新建报文" : "编辑报文",
                new[] { "通道", "CAN ID（十六进制，标准 3 位或扩展 8 位）", "DLC", "报文含义" },
                new[] { frame.Bus, frame.Id, frame.Length.ToString(format), frame.Meaning }, values =>
                {
                    frame.Bus = values[0].Trim();
                    frame.Id = values[1].Trim().ToUpperInvariant();
                    if (frame.Id.StartsWith("0X", StringComparison.Ordinal)) frame.Id = frame.Id.Substring(2);
                    int count;
                    if (!int.TryParse(values[2], out count)) throw new InvalidDataException("DLC 须为字节数。");
                    frame.Length = count;
                    frame.Meaning = values[3].Trim();
                    ProfileLibrary.Validate(work);
                    return true;
                });
            if (accepted && SaveProfile(work, owner)) refresh(work.Id, frame.Bus + "/" + frame.Id);
        }

        void ManageSignal(Window owner, ComboBox profiles, ListBox frames, ListBox signals, Action<string, string> refresh, string task)
        {
            var chosen = profiles.SelectedItem as VehiclePreset;
            var row = frames.SelectedItem as ConfirmedFrame;
            if (chosen == null || row == null) return;
            var work = ProfileLibrary.Copy(chosen);
            var frame = work.Find(row.Bus, row.Id);
            var selected = signals.SelectedItem as ConfirmedSignal;
            var existing = selected == null ? null : frame.Signals.First(item => item.Name == selected.Name);
            bool accepted;
            if (task == "移除信号")
            {
                if (existing == null || MessageBox.Show(owner, "从车型库移除 " + existing.Name + "？", task,
                    MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;
                accepted = frame.Signals.Remove(existing);
            }
            else
            {
                if (task == "编辑信号" && existing == null) return;
                accepted = EditSignal(owner, work, frame, task == "新增信号" ? null : existing, new ConfirmedSignal());
            }
            if (accepted && SaveProfile(work, owner)) refresh(work.Id, frame.Bus + "/" + frame.Id);
        }

        static void ExportPreset(Window owner, VehiclePreset profile, bool dbc)
        {
            if (profile == null) return;
            object bus = null;
            if (dbc)
            {
                if (profile.Frames.Count == 0) { MessageBox.Show(owner, "先添加一条报文。", "导出 DBC"); return; }
                bus = ChooseItem(owner, "按通道导出 DBC", "每个 DBC 文件使用一个 CAN 通道。",
                    profile.Frames.Select(x => x.Bus).Distinct().Cast<object>());
                if (bus == null) return;
            }
            var file = new SaveFileDialog { Filter = dbc ? "CAN Database|*.dbc" : "车型 JSON|*.json",
                FileName = dbc ? "Vehicle-" + bus + ".dbc" : "Vehicle-preset.json" };
            if (file.ShowDialog(owner) != true) return;
            try
            {
                if (dbc) File.WriteAllText(file.FileName, ProfileLibrary.Dbc(profile, bus.ToString()), ProfileLibrary.Utf8);
                else ProfileLibrary.Export(file.FileName, profile);
            }
            catch (Exception ex) { MessageBox.Show(owner, ex.Message, "导出车型库"); }
        }

        static DockPanel LibraryColumn(Grid grid, int index, string title, Control contents)
        {
            var panel = new DockPanel { Margin = new Thickness(index == 0 ? 0 : 8, 0, 0, 0) };
            var heading = new TextBlock { Text = title, FontWeight = FontWeights.SemiBold, Margin = new Thickness(0, 0, 0, 6) };
            DockPanel.SetDock(heading, Dock.Top);
            panel.Children.Add(heading);
            panel.Children.Add(contents);
            Grid.SetColumn(panel, index);
            grid.Children.Add(panel);
            return panel;
        }

        static Window NewDialog(Window owner, string title, double width, double height)
        {
            return new Window { Owner = owner, Title = title, Width = Math.Min(width, SystemParameters.WorkArea.Width), Height = Math.Min(height, SystemParameters.WorkArea.Height),
                WindowStartupLocation = WindowStartupLocation.CenterOwner, ShowInTaskbar = false,
                FontFamily = new System.Windows.Media.FontFamily("Segoe UI, Microsoft YaHei UI"), FontSize = 13 };
        }

        static Button AddButton(Panel panel, string label, Action action)
        {
            var button = new Button { Content = label, Padding = new Thickness(10, 5, 10, 5), Margin = new Thickness(0, 0, 6, 4) };
            button.Click += (s, e) => action();
            panel.Children.Add(button);
            return button;
        }

        static object ChooseItem(Window owner, string title, string label, IEnumerable<object> items)
        {
            var dialog = NewDialog(owner, title, 530, 325);
            var root = new DockPanel { Margin = new Thickness(16) };
            dialog.Content = root;
            var description = new TextBlock { Text = label, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 10) };
            DockPanel.SetDock(description, Dock.Top);
            root.Children.Add(description);
            var bottom = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 8, 0, 0) };
            DockPanel.SetDock(bottom, Dock.Bottom);
            root.Children.Add(bottom);
            var list = new ListBox { ItemsSource = items.ToArray(), SelectedIndex = 0 };
            root.Children.Add(list);
            AddButton(bottom, "选择", () => { if (list.SelectedItem != null) dialog.DialogResult = true; }).IsDefault = true;
            AddButton(bottom, "取消", () => dialog.DialogResult = false).IsCancel = true;
            return dialog.ShowDialog() == true ? list.SelectedItem : null;
        }

        static bool EditFields(Window owner, string title, string[] labels, string[] initial, Func<string[], bool> accept, params int[] multiline)
        {
            var dialog = NewDialog(owner, title, 640, labels.Length >= 8 ? 730 : 390);
            var root = new DockPanel { Margin = new Thickness(18) };
            dialog.Content = root;
            var bottom = new StackPanel { Margin = new Thickness(0, 9, 0, 0) };
            DockPanel.SetDock(bottom, Dock.Bottom);
            root.Children.Add(bottom);
            var error = new TextBlock { Foreground = System.Windows.Media.Brushes.DarkRed, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 6) };
            bottom.Children.Add(error);
            var actions = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
            bottom.Children.Add(actions);
            var stack = new StackPanel { Margin = new Thickness(0, 0, 10, 0) };
            root.Children.Add(new ScrollViewer { VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Content = stack });
            var inputs = new List<TextBox>();
            for (int i = 0; i < labels.Length; i++)
            {
                bool multi = multiline.Contains(i);
                var input = new TextBox { Text = initial[i], MinHeight = multi ? 62 : 28, MaxHeight = multi ? 112 : 38,
                    AcceptsReturn = multi, TextWrapping = multi ? TextWrapping.Wrap : TextWrapping.NoWrap,
                    VerticalScrollBarVisibility = multi ? ScrollBarVisibility.Auto : ScrollBarVisibility.Hidden, Padding = new Thickness(4) };
                stack.Children.Add(new Label { Content = labels[i], Target = input, Padding = new Thickness(0, 5, 0, 3) });
                stack.Children.Add(input);
                inputs.Add(input);
            }
            AddButton(actions, "保存", () =>
            {
                try { if (accept(inputs.Select(x => x.Text).ToArray())) dialog.DialogResult = true; }
                catch (Exception ex) { error.Text = ex.Message; }
            }).IsDefault = true;
            AddButton(actions, "取消", () => dialog.DialogResult = false).IsCancel = true;
            dialog.Loaded += (s, e) => inputs[0].Focus();
            return dialog.ShowDialog() == true;
        }
    }
}
