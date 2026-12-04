package com.can.signal.lab;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity implements Elm327Session.Listener, BleElm327Session.Listener {
    private static final int REQUEST_BT = 41;
    private static final int CREATE_JSON = 42;
    private static final int OPEN_JSON = 43;

    private final LinkedHashMap<String, FrameAccumulator> discovered = new LinkedHashMap<>();
    private final ArrayList<ProfileStore.EngineProfile> profiles = new ArrayList<>();
    private final ArrayList<BluetoothDevice> devices = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ArrayAdapter<String> deviceAdapter;
    private ArrayAdapter<String> profileAdapter;
    private ArrayAdapter<String> frameAdapter;
    private Spinner transportSpinner;
    private Spinner deviceSpinner;
    private Spinner profileSpinner;
    private ListView frameList;
    private TextView status;
    private TextView frameStats;
    private TextView signals;
    private EditText busEdit;
    private EditText meaningEdit;
    private EditText lengthEdit;
    private Button connectButton;
    private Elm327Session session;
    private BleElm327Session bleSession;
    private BluetoothLeScanner bleScanner;
    private ScanCallback bleScanCallback;
    private boolean bleScanning;
    private String currentFrameId = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        profiles.addAll(ProfileStore.load(this));
        buildUi();
        requestBluetoothPermission();
        refreshDevices();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(245, 242, 234));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(root);

        TextView title = text("CAN Signal Lab Mobile", 24, Color.rgb(18, 33, 43));
        title.setTypeface(null, 1);
        root.addView(title);
        root.addView(text("手机蓝牙采集 · CAN ID 逆向 · 发动机配置清单", 13, Color.rgb(95, 107, 112)));
        status = text("准备就绪。先在系统蓝牙设置中配对 ELM327。", 13, Color.rgb(30, 107, 97));
        status.setPadding(0, dp(10), 0, dp(8));
        root.addView(status);

        root.addView(section("连接 ELM327"));
        transportSpinner = new Spinner(this);
        ArrayAdapter<String> transportAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"经典蓝牙 SPP（已配对）", "BLE UART（扫描）"});
        transportSpinner.setAdapter(transportAdapter);
        transportSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener() {
            @Override public void onItemSelected(int position) {
                stopBleScan();
                if (deviceSpinner != null) refreshDevices();
            }
        });
        root.addView(transportSpinner, full());
        deviceSpinner = new Spinner(this);
        deviceAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>());
        deviceSpinner.setAdapter(deviceAdapter);
        root.addView(deviceSpinner, full());
        LinearLayout connectionButtons = row();
        Button refresh = button("刷新已配对设备");
        refresh.setOnClickListener(v -> refreshDevices());
        Button settings = button("蓝牙设置");
        settings.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        connectButton = button("开始只听");
        connectButton.setOnClickListener(v -> toggleConnection());
        connectionButtons.addView(refresh, weight());
        connectionButtons.addView(settings, weight());
        connectionButtons.addView(connectButton, weight());
        root.addView(connectionButtons);
        root.addView(text("经典蓝牙需要先配对，BLE 模式会扫描 FFF0、FFE0、Nordic UART 等常见 UART 设备。廉价适配器名称可能显示为空。", 12, Color.rgb(95, 107, 112)));

        root.addView(section("发动机配置文件"));
        profileSpinner = new Spinner(this);
        profileAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>());
        profileSpinner.setAdapter(profileAdapter);
        profileSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener() {
            @Override public void onItemSelected(int position) { showProfile(position); }
        });
        root.addView(profileSpinner, full());
        LinearLayout profileButtons = row();
        Button newProfile = button("新建发动机");
        newProfile.setOnClickListener(v -> newProfileDialog());
        Button export = button("导出 JSON");
        export.setOnClickListener(v -> exportProfile());
        Button importButton = button("导入 JSON");
        importButton.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE), OPEN_JSON));
        profileButtons.addView(newProfile, weight());
        profileButtons.addView(export, weight());
        profileButtons.addView(importButton, weight());
        root.addView(profileButtons);

        root.addView(section("实时 CAN 帧"));
        frameList = new ListView(this);
        frameAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        frameList.setAdapter(frameAdapter);
        frameList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < discovered.size()) {
                currentFrameId = new ArrayList<>(discovered.keySet()).get(position);
                renderFrame();
            }
        });
        root.addView(frameList, new LinearLayout.LayoutParams(-1, dp(250)));
        frameStats = text("尚未收到帧。", 12, Color.rgb(95, 107, 112));
        root.addView(frameStats);

        root.addView(section("选中 CAN ID 的含义"));
        LinearLayout frameEditor = new LinearLayout(this);
        frameEditor.setOrientation(LinearLayout.VERTICAL);
        busEdit = edit("总线，例如 HS-CAN", "HS-CAN");
        meaningEdit = edit("报文含义，例如发动机转速广播", "");
        lengthEdit = edit("长度", "8");
        frameEditor.addView(busEdit, full());
        frameEditor.addView(meaningEdit, full());
        frameEditor.addView(lengthEdit, full());
        root.addView(frameEditor);
        LinearLayout frameButtons = row();
        Button saveFrame = button("保存 CAN ID");
        saveFrame.setOnClickListener(v -> saveCurrentFrame());
        Button addSignal = button("添加信号算法");
        addSignal.setOnClickListener(v -> signalDialog());
        Button editSignal = button("编辑已有信号");
        editSignal.setOnClickListener(v -> chooseSignalDialog());
        frameButtons.addView(saveFrame, weight());
        frameButtons.addView(addSignal, weight());
        frameButtons.addView(editSignal, weight());
        root.addView(frameButtons);
        signals = text("该 ID 还没有已保存的信号。把每次验证成功的字段逐条加入。", 13, Color.rgb(18, 33, 43));
        signals.setPadding(0, dp(10), 0, dp(8));
        root.addView(signals);
        root.addView(text("保存的内容包含字节范围、端序、位宽、缩放、偏移、单位、枚举值和验证依据。配置文件会保存在手机本地。", 12, Color.rgb(95, 107, 112)));

        setContentView(scroll);
        updateProfileAdapter();
    }

    private void requestBluetoothPermission() {
        ArrayList<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.BLUETOOTH_SCAN);
        } else if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), REQUEST_BT);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_BT) refreshDevices();
    }

    private void refreshDevices() {
        try {
            if (!hasBluetoothPermission()) {
                requestBluetoothPermission();
                return;
            }
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) { setStatus("手机没有蓝牙硬件。", true); return; }
            if (isBleMode()) {
                scanBleDevices(adapter);
                return;
            }
            devices.clear();
            devices.addAll(adapter.getBondedDevices());
            Collections.sort(devices, Comparator.comparing(this::deviceName));
            ArrayList<String> labels = new ArrayList<>();
            for (BluetoothDevice device : devices) labels.add(deviceName(device) + " · " + device.getAddress());
            deviceAdapter.clear();
            deviceAdapter.addAll(labels);
            deviceAdapter.notifyDataSetChanged();
            setStatus(devices.isEmpty() ? "没有已配对设备，请点蓝牙设置完成配对。" : "已加载 " + devices.size() + " 个已配对蓝牙设备。", false);
        } catch (SecurityException ex) { setStatus("蓝牙权限未授予，请允许附近设备权限。", true); }
    }

    private boolean hasBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isBleMode() { return transportSpinner != null && transportSpinner.getSelectedItemPosition() == 1; }

    private void scanBleDevices(BluetoothAdapter adapter) {
        if (!adapter.isEnabled()) { setStatus("请先打开手机蓝牙。", true); return; }
        stopBleScan();
        try {
            bleScanner = adapter.getBluetoothLeScanner();
            if (bleScanner == null) { setStatus("手机不支持 BLE 扫描。", true); return; }
            devices.clear();
            deviceAdapter.clear();
            deviceAdapter.notifyDataSetChanged();
            bleScanning = true;
            bleScanCallback = new ScanCallback() {
                @Override public void onScanResult(int callbackType, ScanResult result) {
                    addBleDevice(result.getDevice());
                }
                @Override public void onBatchScanResults(List<ScanResult> results) {
                    for (ScanResult result : results) addBleDevice(result.getDevice());
                }
                @Override public void onScanFailed(int errorCode) {
                    bleScanning = false;
                    setStatus("BLE 扫描失败：" + errorCode, true);
                }
            };
            bleScanner.startScan(bleScanCallback);
            setStatus("正在扫描 BLE UART 适配器，约 8 秒…", false);
            mainHandler.postDelayed(this::stopBleScan, 8000);
        } catch (SecurityException ex) { setStatus("没有 BLE 扫描权限。", true); }
    }

    private void addBleDevice(BluetoothDevice device) {
        if (device == null) return;
        try {
            for (BluetoothDevice existing : devices) if (existing.getAddress().equals(device.getAddress())) return;
            devices.add(device);
            ArrayList<String> labels = new ArrayList<>();
            for (BluetoothDevice item : devices) labels.add(deviceName(item) + " · " + item.getAddress());
            deviceAdapter.clear();
            deviceAdapter.addAll(labels);
            deviceAdapter.notifyDataSetChanged();
        } catch (SecurityException ignored) { }
    }

    private void stopBleScan() {
        if (!bleScanning) return;
        bleScanning = false;
        try {
            if (bleScanner != null && bleScanCallback != null) bleScanner.stopScan(bleScanCallback);
        } catch (SecurityException ignored) { }
        if (isBleMode() && !devices.isEmpty()) setStatus("BLE 扫描完成，发现 " + devices.size() + " 个设备。", false);
    }

    private void toggleConnection() {
        if (session != null || bleSession != null) {
            if (session != null) session.stop();
            if (bleSession != null) bleSession.stop();
            session = null;
            bleSession = null;
            connectButton.setText("开始只听");
            return;
        }
        if (devices.isEmpty() || deviceSpinner.getSelectedItemPosition() < 0) {
            toast(isBleMode() ? "请先扫描 BLE ELM327" : "请先配对并刷新 ELM327"); return;
        }
        try {
            if (isBleMode()) stopBleScan();
            BluetoothDevice selected = devices.get(deviceSpinner.getSelectedItemPosition());
            if (isBleMode()) bleSession = new BleElm327Session(this, selected, this);
            else session = new Elm327Session(selected, this);
            connectButton.setText("停止采集");
            if (bleSession != null) bleSession.start();
            else session.start();
        } catch (SecurityException ex) { setStatus("缺少蓝牙权限。", true); }
    }

    @Override public void onFrame(CanFrame frame) {
        FrameAccumulator accumulator = discovered.get(frame.key());
        if (accumulator == null) {
            accumulator = new FrameAccumulator(frame);
            discovered.put(frame.key(), accumulator);
        } else accumulator.add(frame);
        refreshFrameRows();
        if (currentFrameId.isEmpty()) {
            currentFrameId = frame.id;
            renderFrame();
        }
    }

    @Override public void onStatus(String message) { setStatus(message, false); }
    @Override public void onError(String message) {
        setStatus(message, true);
        connectButton.setText("开始只听");
        session = null;
        bleSession = null;
    }

    private void refreshFrameRows() {
        ArrayList<String> rows = new ArrayList<>();
        for (FrameAccumulator item : discovered.values()) rows.add(item.label());
        frameAdapter.clear();
        frameAdapter.addAll(rows);
        frameAdapter.notifyDataSetChanged();
        frameStats.setText("已发现 " + rows.size() + " 个 CAN ID。点击一行，把它加入当前发动机配置。");
        if (!currentFrameId.isEmpty()) renderFrame();
    }

    private void renderFrame() {
        if (currentFrameId.isEmpty()) return;
        FrameAccumulator seen = discovered.get(currentFrameId);
        ProfileStore.EngineProfile profile = selectedProfile();
        ProfileStore.FrameDef frame = profile == null ? null : findFrame(profile, currentFrameId);
        busEdit.setText(frame == null ? "HS-CAN" : frame.bus);
        meaningEdit.setText(frame == null ? "" : frame.meaning);
        lengthEdit.setText(String.valueOf(frame == null && seen != null ? seen.last.data.length : frame == null ? 8 : frame.length));
        StringBuilder out = new StringBuilder();
        out.append("0x").append(currentFrameId).append("  ");
        if (seen != null) out.append("样本 ").append(seen.count).append(" · 最新 ").append(seen.last.hex()).append("\n");
        if (frame == null || frame.signals.isEmpty()) out.append("还没有已保存信号。先保存 CAN ID 含义，再添加信号算法。");
        else {
            out.append("已保存信号\n");
            for (ProfileStore.SignalDef signal : frame.signals) out.append("• ").append(signal.name).append(" · ")
                    .append(signal.meaning).append(" · ").append(signal.algorithm()).append(signal.unit.isEmpty() ? "" : " · " + signal.unit).append("\n");
        }
        signals.setText(out.toString());
    }

    private void saveCurrentFrame() {
        if (currentFrameId.isEmpty()) { toast("请先从实时帧列表选择一个 CAN ID"); return; }
        ProfileStore.EngineProfile profile = selectedProfile();
        if (profile == null) return;
        ProfileStore.FrameDef frame = ProfileStore.findOrCreate(profile, currentFrameId);
        frame.bus = value(busEdit);
        frame.meaning = value(meaningEdit);
        frame.length = intValue(lengthEdit, 8, 0, 8);
        ProfileStore.save(this, profiles);
        renderFrame();
        toast("已保存到「" + profile.label() + "」");
    }

    private void signalDialog() { signalDialog(null); }

    private void chooseSignalDialog() {
        ProfileStore.EngineProfile profile = selectedProfile();
        ProfileStore.FrameDef frame = profile == null ? null : findFrame(profile, currentFrameId);
        if (frame == null || frame.signals.isEmpty()) { toast("当前 ID 还没有已保存信号"); return; }
        String[] names = new String[frame.signals.size()];
        for (int i = 0; i < names.length; i++) names[i] = frame.signals.get(i).name + " · " + frame.signals.get(i).meaning;
        new android.app.AlertDialog.Builder(this).setTitle("选择要编辑的信号").setItems(names,
                (dialog, which) -> signalDialog(frame.signals.get(which))).show();
    }

    private void signalDialog(ProfileStore.SignalDef existing) {
        if (currentFrameId.isEmpty()) { toast("请先选择 CAN ID"); return; }
        ProfileStore.EngineProfile profile = selectedProfile();
        if (profile == null) return;
        final ProfileStore.FrameDef frame = ProfileStore.findOrCreate(profile, currentFrameId);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(4), dp(18), 0);
        EditText name = edit("信号名称，例如 EngineRPM", "");
        EditText meaning = edit("数值含义，例如 发动机转速", "");
        EditText unit = edit("单位，例如 rpm", "");
        EditText start = edit("起始字节 0-7", "0");
        EditText length = edit("字节长度", "2");
        EditText shift = edit("右移位数", "0");
        EditText width = edit("位宽", "16");
        EditText scale = edit("比例 scale", "1");
        EditText offset = edit("偏移 offset", "0");
        EditText evidence = edit("验证依据，例如 与诊断仪 2000 rpm 对齐", "");
        EditText enums = edit("枚举值，每行 raw=含义", "");
        CheckBox little = new CheckBox(this); little.setText("小端（Intel）"); little.setTextSize(13);
        CheckBox signed = new CheckBox(this); signed.setText("有符号补码"); signed.setTextSize(13);
        if (existing != null) {
            name.setText(existing.name); meaning.setText(existing.meaning); unit.setText(existing.unit);
            start.setText(String.valueOf(existing.start)); length.setText(String.valueOf(existing.length));
            shift.setText(String.valueOf(existing.shift)); width.setText(String.valueOf(existing.width));
            scale.setText(String.valueOf(existing.scale)); offset.setText(String.valueOf(existing.offset));
            evidence.setText(existing.evidence); little.setChecked(existing.little); signed.setChecked(existing.signed);
            StringBuilder enumText = new StringBuilder();
            for (String line : existing.enums) { if (enumText.length() > 0) enumText.append('\n'); enumText.append(line); }
            enums.setText(enumText.toString());
        }
        for (EditText field : new EditText[]{name, meaning, unit, start, length, shift, width, scale, offset, evidence, enums}) box.addView(field, full());
        box.addView(little); box.addView(signed);
        new android.app.AlertDialog.Builder(this).setTitle(existing == null ? "保存一个已验证信号" : "编辑已验证信号").setView(box)
                .setNegativeButton("取消", null).setPositiveButton("保存", (dialog, which) -> {
                    ProfileStore.SignalDef signal = new ProfileStore.SignalDef();
                    signal.name = value(name); signal.meaning = value(meaning); signal.unit = value(unit);
                    signal.start = intValue(start, 0, 0, 7); signal.length = intValue(length, 1, 1, 8);
                    signal.shift = intValue(shift, 0, 0, 63); signal.width = intValue(width, signal.length * 8, 1, 64);
                    signal.scale = doubleValue(scale, 1); signal.offset = doubleValue(offset, 0);
                    signal.evidence = value(evidence); signal.little = little.isChecked(); signal.signed = signed.isChecked();
                    String[] enumLines = value(enums).split("\\r?\\n");
                    for (String line : enumLines) if (!line.trim().isEmpty()) signal.enums.add(line.trim());
                    if (signal.name.isEmpty() || signal.meaning.isEmpty()) { toast("信号名称和数值含义不能为空"); return; }
                    if (signal.start + signal.length > frame.length || signal.shift + signal.width > signal.length * 8) {
                        toast("字节范围或位宽超出该 CAN ID 长度");
                        return;
                    }
                    if (existing == null) frame.signals.add(signal);
                    else {
                        int index = frame.signals.indexOf(existing);
                        if (index >= 0) frame.signals.set(index, signal);
                    }
                    ProfileStore.save(this, profiles);
                    renderFrame();
                    toast("已添加信号算法");
                }).show();
    }

    private void newProfileDialog() {
        LinearLayout box = new LinearLayout(this); box.setPadding(dp(18), 0, dp(18), 0); box.setOrientation(LinearLayout.VERTICAL);
        EditText name = edit("发动机名称，例如 Mazda MZR 2.5", "");
        EditText build = edit("年款 / PCM / 变速箱", "");
        box.addView(name, full()); box.addView(build, full());
        new android.app.AlertDialog.Builder(this).setTitle("新建发动机配置").setView(box).setNegativeButton("取消", null)
                .setPositiveButton("创建", (d, w) -> {
                    if (value(name).isEmpty()) { toast("请填写发动机名称"); return; }
                    ProfileStore.EngineProfile profile = new ProfileStore.EngineProfile();
                    profile.name = value(name); profile.build = value(build); profiles.add(profile);
                    ProfileStore.save(this, profiles); updateProfileAdapter(); profileSpinner.setSelection(profiles.size() - 1);
                }).show();
    }

    private void exportProfile() {
        ProfileStore.EngineProfile profile = selectedProfile();
        if (profile == null) return;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, safeFileName(profile.label()) + ".json");
        pendingExport = ProfileStore.exportText(profile);
        startActivityForResult(intent, CREATE_JSON);
    }
    private String pendingExport = "";

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        try {
            if (request == CREATE_JSON) {
                OutputStream out = getContentResolver().openOutputStream(data.getData());
                if (out != null) { out.write(pendingExport.getBytes(StandardCharsets.UTF_8)); out.close(); toast("配置已导出"); }
            } else if (request == OPEN_JSON) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(getContentResolver().openInputStream(data.getData()), StandardCharsets.UTF_8));
                StringBuilder text = new StringBuilder(); String line;
                while ((line = reader.readLine()) != null) text.append(line).append('\n');
                ProfileStore.EngineProfile profile = ProfileStore.fromJson(new JSONObject(text.toString()));
                profile.id = java.util.UUID.randomUUID().toString();
                profiles.add(profile); ProfileStore.save(this, profiles); updateProfileAdapter();
                profileSpinner.setSelection(profiles.size() - 1); toast("配置已导入");
            }
        } catch (Exception ex) { toast("文件读写失败：" + ex.getMessage()); }
    }

    private void updateProfileAdapter() {
        ArrayList<String> labels = new ArrayList<>();
        for (ProfileStore.EngineProfile profile : profiles) labels.add(profile.label());
        profileAdapter.clear(); profileAdapter.addAll(labels); profileAdapter.notifyDataSetChanged();
    }
    private void showProfile(int position) { if (position >= 0 && position < profiles.size()) { renderFrame(); } }
    private ProfileStore.EngineProfile selectedProfile() {
        int position = profileSpinner == null ? -1 : profileSpinner.getSelectedItemPosition();
        return position >= 0 && position < profiles.size() ? profiles.get(position) : null;
    }
    private ProfileStore.FrameDef findFrame(ProfileStore.EngineProfile profile, String id) {
        for (ProfileStore.FrameDef frame : profile.frames) if (frame.id.equalsIgnoreCase(id)) return frame;
        return null;
    }

    private void setStatus(String message, boolean error) { status.setText(message); status.setTextColor(error ? Color.rgb(170, 55, 42) : Color.rgb(30, 107, 97)); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private String deviceName(BluetoothDevice d) { try { return d.getName() == null ? "未命名 ELM327" : d.getName(); } catch (SecurityException ex) { return "蓝牙设备"; } }
    private String value(EditText field) { return field.getText().toString().trim(); }
    private int intValue(EditText field, int fallback, int min, int max) { try { return Math.max(min, Math.min(max, Integer.parseInt(value(field)))); } catch (Exception ex) { return fallback; } }
    private double doubleValue(EditText field, double fallback) { try { return Double.parseDouble(value(field)); } catch (Exception ex) { return fallback; } }
    private String safeFileName(String value) { return value.replaceAll("[^a-zA-Z0-9一-龥._-]+", "_"); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) { TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color); t.setPadding(0, dp(4), 0, dp(4)); return t; }
    private TextView section(String value) { TextView t = text(value, 16, Color.rgb(30, 107, 97)); t.setTypeface(null, 1); t.setPadding(0, dp(16), 0, dp(6)); return t; }
    private EditText edit(String hint, String value) { EditText e = new EditText(this); e.setHint(hint); e.setText(value); e.setTextSize(14); e.setSingleLine(hint.indexOf("枚举") < 0 && hint.indexOf("依据") < 0); e.setPadding(dp(8), dp(4), dp(8), dp(4)); return e; }
    private Button button(String label) { Button b = new Button(this); b.setText(label); b.setTextSize(12); b.setAllCaps(false); return b; }
    private LinearLayout row() { LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL); return row; }
    private LinearLayout.LayoutParams full() { return new LinearLayout.LayoutParams(-1, -2); }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }

    @Override protected void onDestroy() {
        stopBleScan();
        if (session != null) session.stop();
        if (bleSession != null) bleSession.stop();
        super.onDestroy();
    }

    private static final class FrameAccumulator {
        final String id; int count; long lastTime; long period; CanFrame last; int changedMask;
        FrameAccumulator(CanFrame frame) { id = frame.id; add(frame); }
        void add(CanFrame frame) {
            if (last != null) {
                period = period == 0 ? frame.time - last.time : (period * 7 + frame.time - last.time) / 8;
                int length = Math.min(last.data.length, frame.data.length);
                for (int i = 0; i < length; i++) changedMask |= (last.data[i] ^ frame.data[i]) & 0xFF;
            }
            last = frame; lastTime = frame.time; count++;
        }
        String label() { return "0x" + id + " · " + count + "帧 · " + (period == 0 ? "—" : String.format(Locale.US, "%.1f Hz", 1000.0 / Math.max(1, period))) + " · " + last.hex(); }
    }

    private abstract static class SimpleItemSelectedListener implements android.widget.AdapterView.OnItemSelectedListener {
        @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
            onItemSelected(position);
        }
        @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        abstract void onItemSelected(int position);
    }
}
