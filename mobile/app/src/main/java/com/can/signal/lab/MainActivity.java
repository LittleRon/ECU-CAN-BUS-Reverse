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
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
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
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity implements Elm327Session.Listener, BleElm327Session.Listener {
    private static final int REQUEST_BT = 41;
    private static final int CREATE_JSON = 42;
    private static final int OPEN_JSON = 43;
    private static final int BG = Color.rgb(246, 248, 247);
    private static final int SURFACE = Color.WHITE;
    private static final int SURFACE_ALT = Color.rgb(232, 242, 239);
    private static final int INK = Color.rgb(20, 36, 45);
    private static final int MUTED = Color.rgb(92, 111, 116);
    private static final int TEAL = Color.rgb(18, 126, 111);
    private static final int TEAL_DARK = Color.rgb(8, 92, 79);
    private static final int LINE = Color.rgb(214, 226, 222);
    private static final int ERROR = Color.rgb(180, 65, 59);

    private final LinkedHashMap<String, FrameAccumulator> discovered = new LinkedHashMap<>();
    private final ArrayList<ProfileStore.EngineProfile> profiles = new ArrayList<>();
    private final ArrayList<BluetoothDevice> devices = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ArrayAdapter<String> deviceAdapter;
    private ArrayAdapter<String> profileAdapter;
    private FrameAdapter frameAdapter;
    private Spinner transportSpinner;
    private Spinner deviceSpinner;
    private Spinner profileSpinner;
    private ListView frameList;
    private TextView status;
    private TextView frameStats;
    private TextView signals;
    private TextView aiStatus;
    private TextView aiResult;
    private TextView aiLiveStatus;
    private TextView aiLiveResult;
    private EditText busEdit;
    private EditText meaningEdit;
    private EditText lengthEdit;
    private EditText aiBaseUrlEdit;
    private EditText aiKeyEdit;
    private EditText aiModelEdit;
    private EditText aiExtraEdit;
    private CheckBox aiEnabledCheck;
    private Button connectButton;
    private Button collectTab;
    private Button configTab;
    private Button signalTab;
    private LinearLayout collectPage;
    private LinearLayout configPage;
    private LinearLayout signalPage;
    private ScrollView contentScroll;
    private TextView selectedFrameLabel;
    private Elm327Session session;
    private BleElm327Session bleSession;
    private BluetoothLeScanner bleScanner;
    private ScanCallback bleScanCallback;
    private boolean bleScanning;
    private boolean frameRefreshScheduled;
    private String currentFrameId = "";
    private AiConfig aiConfig;
    private AiAnalyzer aiAnalyzer;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        profiles.addAll(ProfileStore.load(this));
        aiConfig = AiConfig.load(this);
        buildUi();
        requestBluetoothPermission();
        refreshDevices();
    }

    private void buildUi() {
        getWindow().setStatusBarColor(INK);
        getWindow().setNavigationBarColor(INK);
        getWindow().getDecorView().setSystemUiVisibility(0);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(24));
        contentScroll = scroll;
        scroll.addView(root);

        LinearLayout hero = card(INK, 24);
        hero.setPadding(dp(20), dp(20), dp(20), dp(20));
        LinearLayout heroTop = row();
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView mark = text("CAN", 12, Color.WHITE);
        mark.setGravity(Gravity.CENTER);
        mark.setTypeface(null, 1);
        mark.setBackground(round(TEAL, 12));
        heroTop.addView(mark, new LinearLayout.LayoutParams(dp(48), dp(32)));
        LinearLayout heroCopy = new LinearLayout(this);
        heroCopy.setOrientation(LinearLayout.VERTICAL);
        heroCopy.setPadding(dp(12), 0, 0, 0);
        TextView title = text("Signal Lab", 24, Color.WHITE);
        title.setTypeface(null, 1);
        heroCopy.addView(title);
        heroCopy.addView(text("把实时 CAN 帧变成可验证的发动机知识", 13, Color.rgb(190, 210, 206)));
        heroTop.addView(heroCopy, weight());
        hero.addView(heroTop);
        root.addView(hero, margins(-1, -2, 0, 0, 0, 14));

        LinearLayout statusCard = card(SURFACE, 18);
        statusCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout statusRow = row();
        TextView statusDot = text("●", 12, TEAL);
        statusDot.setPadding(0, 0, dp(8), 0);
        statusRow.addView(statusDot);
        status = text("准备就绪。先在系统蓝牙设置中配对 ELM327。", 13, INK);
        statusRow.addView(status, weight());
        statusCard.addView(statusRow);
        root.addView(statusCard, margins(-1, -2, 0, 0, 0, 16));

        collectPage = new LinearLayout(this);
        collectPage.setOrientation(LinearLayout.VERTICAL);
        configPage = new LinearLayout(this);
        configPage.setOrientation(LinearLayout.VERTICAL);
        signalPage = new LinearLayout(this);
        signalPage.setOrientation(LinearLayout.VERTICAL);

        LinearLayout connection = card(SURFACE, 20);
        connection.setPadding(dp(16), dp(16), dp(16), dp(16));
        connection.addView(eyebrow("连接"));
        connection.addView(text("选择一个适配器开始监听", 19, INK), margins(-1, -2, 0, 0, 0, 4));
        connection.addView(text("只读模式不会向车辆发送诊断指令。", 12, MUTED), margins(-1, -2, 0, 0, 0, 14));

        transportSpinner = new Spinner(this);
        transportSpinner.setBackground(fieldBackground());
        ArrayAdapter<String> transportAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"经典蓝牙 SPP · 已配对", "BLE UART · 扫描"});
        transportSpinner.setAdapter(transportAdapter);
        transportSpinner.setContentDescription("连接方式");
        transportSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener() {
            @Override public void onItemSelected(int position) {
                stopBleScan();
                if (deviceSpinner != null) refreshDevices();
            }
        });
        connection.addView(fieldBlock("连接方式", transportSpinner), margins(-1, -2, 0, 0, 0, 10));

        deviceSpinner = new Spinner(this);
        deviceSpinner.setBackground(fieldBackground());
        deviceAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>());
        deviceSpinner.setAdapter(deviceAdapter);
        deviceSpinner.setContentDescription("蓝牙设备");
        connection.addView(fieldBlock("设备", deviceSpinner), margins(-1, -2, 0, 0, 0, 12));

        LinearLayout connectionButtons = row();
        Button refresh = button("刷新设备", false);
        refresh.setOnClickListener(v -> refreshDevices());
        Button settings = button("打开蓝牙设置", false);
        settings.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        connectionButtons.addView(refresh, weightWith(8));
        connectionButtons.addView(settings, weightWith(8));
        connection.addView(connectionButtons, margins(-1, -2, 0, 0, 0, 10));
        connectButton = button("开始监听", true);
        connectButton.setOnClickListener(v -> toggleConnection());
        connection.addView(connectButton, margins(-1, -2, 0, 0, 0, 10));
        connection.addView(text("经典蓝牙需要先配对。BLE 会扫描常见 UART 服务，并尝试按写入/通知属性自动识别厂商自定义特征。", 12, MUTED));
        collectPage.addView(connection, margins(-1, -2, 0, 0, 0, 14));

        LinearLayout framesCard = card(SURFACE, 20);
        framesCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        framesCard.addView(eyebrow("实时数据"));
        LinearLayout frameHeading = row();
        frameHeading.setGravity(Gravity.CENTER_VERTICAL);
        frameHeading.addView(text("收到的 CAN 帧", 19, INK), weight());
        TextView liveBadge = text("LIVE", 11, TEAL_DARK);
        liveBadge.setGravity(Gravity.CENTER);
        liveBadge.setTypeface(null, 1);
        liveBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        liveBadge.setBackground(round(SURFACE_ALT, 12));
        frameHeading.addView(liveBadge);
        framesCard.addView(frameHeading, margins(-1, -2, 0, 0, 0, 4));
        framesCard.addView(text("点击一行查看报文含义并记录信号算法。", 12, MUTED), margins(-1, -2, 0, 0, 0, 12));
        frameList = new ListView(this);
        frameList.setDivider(null);
        frameList.setSelector(android.R.color.transparent);
        frameList.setVerticalScrollBarEnabled(false);
        frameList.setPadding(0, dp(2), 0, 0);
        frameAdapter = new FrameAdapter();
        frameList.setAdapter(frameAdapter);
        frameList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < discovered.size()) {
                String nextFrameId = new ArrayList<>(discovered.keySet()).get(position);
                if (!nextFrameId.equalsIgnoreCase(currentFrameId)) {
                    cancelAiAnalyzer();
                    if (aiLiveResult != null) aiLiveResult.setText("尚未生成该 ID 的分析结果。");
                    if (aiResult != null) aiResult.setText("尚未生成该 ID 的分析结果。");
                }
                currentFrameId = nextFrameId;
                renderFrame();
                showPage(2);
            }
        });
        framesCard.addView(frameList, new LinearLayout.LayoutParams(-1, dp(286)));
        frameStats = text("尚未收到帧。连接适配器后，实时数据会出现在这里。", 12, MUTED);
        framesCard.addView(frameStats, margins(-1, -2, 0, dp(10), 0, 0));
        collectPage.addView(framesCard, margins(-1, -2, 0, 0, 0, 14));

        LinearLayout liveAiCard = card(SURFACE, 20);
        liveAiCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        liveAiCard.addView(eyebrow("AI 实时跟踪"));
        LinearLayout liveAiHeading = row();
        liveAiHeading.addView(text("当前 ID 的只读分析", 19, INK), weight());
        TextView candidate = text("未验证候选", 11, TEAL_DARK);
        candidate.setTypeface(null, 1);
        candidate.setPadding(dp(9), dp(5), dp(9), dp(5));
        candidate.setBackground(round(SURFACE_ALT, 12));
        liveAiHeading.addView(candidate);
        liveAiCard.addView(liveAiHeading, margins(-1, -2, 0, 0, 0, 4));
        liveAiCard.addView(text("只发送当前选中 CAN ID 的最近样本。AI 结果需要人工复验，不会自动写入已验证信号。", 12, MUTED), margins(-1, -2, 0, 0, 0, 10));
        aiLiveStatus = text("去配置页保存 AI 接口后，开启自动跟踪。", 12, MUTED);
        aiLiveStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        liveAiCard.addView(aiLiveStatus, margins(-1, -2, 0, 0, 0, 6));
        aiLiveResult = text("尚未生成分析结果。", 13, INK);
        aiLiveResult.setPadding(dp(12), dp(12), dp(12), dp(12));
        aiLiveResult.setBackground(round(BG, 12));
        liveAiCard.addView(aiLiveResult, margins(-1, -2, 0, 0, 0, 10));
        Button runAi = button("立即分析当前 ID", true);
        runAi.setOnClickListener(v -> analyzeCurrentFrame());
        liveAiCard.addView(runAi);
        collectPage.addView(liveAiCard, margins(-1, -2, 0, 0, 0, 14));
        root.addView(collectPage);

        LinearLayout profileCard = card(SURFACE, 20);
        profileCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        profileCard.addView(eyebrow("配置库"));
        profileCard.addView(text("发动机配置文件", 19, INK), margins(-1, -2, 0, 0, 0, 4));
        profileCard.addView(text("保存已验证的 CAN ID 和信号算法，方便复用与导出。", 12, MUTED), margins(-1, -2, 0, 0, 0, 14));
        profileSpinner = new Spinner(this);
        profileSpinner.setBackground(fieldBackground());
        profileAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>());
        profileSpinner.setAdapter(profileAdapter);
        profileSpinner.setContentDescription("发动机配置文件");
        profileSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener() {
            @Override public void onItemSelected(int position) { showProfile(position); }
        });
        profileCard.addView(fieldBlock("当前配置", profileSpinner), margins(-1, -2, 0, 0, 0, 12));
        LinearLayout profileButtons = row();
        Button newProfile = button("新建", true);
        newProfile.setOnClickListener(v -> newProfileDialog());
        Button export = button("导出 JSON", false);
        export.setOnClickListener(v -> exportProfile());
        Button importButton = button("导入 JSON", false);
        importButton.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE), OPEN_JSON));
        profileButtons.addView(newProfile, weightWith(8));
        profileButtons.addView(export, weightWith(8));
        profileButtons.addView(importButton, weightWith(8));
        profileCard.addView(profileButtons);
        configPage.addView(profileCard, margins(-1, -2, 0, 0, 0, 14));
        TextView configHint = text("配置会保存在手机本地。导出 JSON 可用于备份或迁移。", 12, MUTED);
        configHint.setPadding(dp(4), dp(4), dp(4), dp(4));
        configPage.addView(configHint);
        LinearLayout aiCard = card(SURFACE, 20);
        aiCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        aiCard.addView(eyebrow("AI 工作台"));
        aiCard.addView(text("实时跟踪解析", 19, INK), margins(-1, -2, 0, 0, 0, 4));
        aiCard.addView(text("连接适配器后，AI 会按节流后的最新样本给出观察、假设和下一步验证。支持 OpenAI 兼容接口和本地网关。", 12, MUTED), margins(-1, -2, 0, 0, 0, 12));
        aiEnabledCheck = new CheckBox(this);
        aiEnabledCheck.setText("监听时自动发送报文快照给 AI");
        aiEnabledCheck.setTextSize(14);
        aiEnabledCheck.setTextColor(INK);
        aiEnabledCheck.setChecked(getPreferences(MODE_PRIVATE).getBoolean("ai_enabled", false));
        aiEnabledCheck.setOnCheckedChangeListener((button, checked) -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("ai_enabled", checked).apply();
            if (!checked) {
                cancelAiAnalyzer();
                setAiStatus("AI 已暂停。开启开关后继续跟踪。", false);
            } else {
                setAiStatus("AI 已启用，等待当前 ID 的下一批样本。", false);
            }
        });
        aiCard.addView(aiEnabledCheck, new LinearLayout.LayoutParams(-1, dp(48)));
        aiBaseUrlEdit = edit("例如 https://api.openai.com/v1", aiConfig.baseUrl);
        aiBaseUrlEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        aiCard.addView(fieldBlock("Base URL", aiBaseUrlEdit), margins(-1, -2, 0, 0, 0, 10));
        aiKeyEdit = edit(aiConfig.apiKey.isEmpty() ? "留空表示网关不需要密钥" : "已保存密钥，留空表示保持不变", "");
        aiKeyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        aiCard.addView(fieldBlock("API Key（仅保存在本机）", aiKeyEdit), margins(-1, -2, 0, 0, 0, 10));
        aiModelEdit = edit("例如 gpt-4o-mini / qwen-plus", aiConfig.model);
        aiModelEdit.setInputType(InputType.TYPE_CLASS_TEXT);
        aiCard.addView(fieldBlock("模型型号", aiModelEdit), margins(-1, -2, 0, 0, 0, 10));
        aiExtraEdit = edit("例如 {\"temperature\":0.2,\"max_tokens\":500}", aiConfig.extraJson);
        aiExtraEdit.setSingleLine(false);
        aiExtraEdit.setMinLines(3);
        aiExtraEdit.setGravity(Gravity.TOP);
        aiCard.addView(fieldBlock("额外模型配置（JSON 对象）", aiExtraEdit), margins(-1, -2, 0, 0, 0, 10));
        LinearLayout aiButtons = row();
        Button saveAi = button("保存 AI 配置", true);
        saveAi.setOnClickListener(v -> saveAiConfig());
        Button testAi = button("测试请求", false);
        testAi.setOnClickListener(v -> testAiRequest());
        Button clearAiKey = button("清除密钥", false);
        clearAiKey.setOnClickListener(v -> {
            aiConfig.apiKey = "";
            aiKeyEdit.setText("");
            aiConfig.save(this);
            setAiStatus("已清除本机保存的 API Key。", false);
        });
        aiButtons.addView(saveAi, weightWith(8));
        aiButtons.addView(testAi, weightWith(8));
        aiButtons.addView(clearAiKey, weightWith(0));
        aiCard.addView(aiButtons, margins(-1, -2, 0, 0, 0, 10));
        aiStatus = text("尚未启动 AI。保存配置后可测试连接。", 12, MUTED);
        aiStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        aiCard.addView(aiStatus, margins(-1, -2, 0, 0, 0, 6));
        aiResult = text("AI 分析结果会显示在这里。", 13, INK);
        aiResult.setPadding(dp(12), dp(12), dp(12), dp(12));
        aiResult.setBackground(round(BG, 12));
        aiCard.addView(aiResult);
        configPage.addView(aiCard, margins(-1, -2, 0, 0, 0, 14));
        root.addView(configPage);

        LinearLayout editorCard = card(SURFACE, 20);
        editorCard.setPadding(dp(16), dp(16), dp(16), dp(16));
        editorCard.addView(eyebrow("信号工作台"));
        editorCard.addView(text("把一条报文记录成知识", 19, INK), margins(-1, -2, 0, 0, 0, 4));
        editorCard.addView(text("先在采集页选中 CAN ID，再填写含义和验证过的字段。", 12, MUTED), margins(-1, -2, 0, 0, 0, 12));
        selectedFrameLabel = text("尚未选择 CAN ID", 14, TEAL_DARK);
        selectedFrameLabel.setTypeface(null, 1);
        selectedFrameLabel.setPadding(dp(12), dp(10), dp(12), dp(10));
        selectedFrameLabel.setBackground(round(SURFACE_ALT, 12));
        editorCard.addView(selectedFrameLabel, margins(-1, -2, 0, 0, 0, 14));
        busEdit = edit("例如 HS-CAN", "HS-CAN");
        busEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        editorCard.addView(fieldBlock("总线", busEdit), margins(-1, -2, 0, 0, 0, 10));
        meaningEdit = edit("例如 发动机转速广播", "");
        meaningEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editorCard.addView(fieldBlock("报文含义", meaningEdit), margins(-1, -2, 0, 0, 0, 10));
        lengthEdit = edit("0–8", "8");
        lengthEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        editorCard.addView(fieldBlock("数据长度（字节）", lengthEdit), margins(-1, -2, 0, 0, 0, 12));
        LinearLayout frameButtons = row();
        Button saveFrame = button("保存报文", true);
        saveFrame.setOnClickListener(v -> saveCurrentFrame());
        Button addSignal = button("添加信号", false);
        addSignal.setOnClickListener(v -> signalDialog());
        Button editSignal = button("编辑信号", false);
        editSignal.setOnClickListener(v -> chooseSignalDialog());
        frameButtons.addView(saveFrame, weightWith(8));
        frameButtons.addView(addSignal, weightWith(8));
        frameButtons.addView(editSignal, weightWith(8));
        editorCard.addView(frameButtons, margins(-1, -2, 0, 0, 0, 14));
        signals = text("该 ID 还没有已保存的信号。保存报文后，逐条添加验证过的字段。", 13, INK);
        signals.setPadding(dp(12), dp(12), dp(12), dp(12));
        signals.setBackground(round(BG, 12));
        editorCard.addView(signals);
        signalPage.addView(editorCard, margins(-1, -2, 0, 0, 0, 14));
        TextView signalHint = text("记录内容包含字节范围、端序、位宽、缩放、偏移、单位、枚举值和验证依据。", 12, MUTED);
        signalHint.setPadding(dp(4), dp(4), dp(4), dp(4));
        signalPage.addView(signalHint);
        root.addView(signalPage);

        LinearLayout bottomNav = row();
        bottomNav.setPadding(dp(8), dp(6), dp(8), dp(10));
        bottomNav.setBackground(round(SURFACE, 0));
        bottomNav.setElevation(dp(8));
        bottomNav.setContentDescription("主导航");
        collectTab = bottomTab("采集", true);
        signalTab = bottomTab("信号", false);
        configTab = bottomTab("配置", false);
        collectTab.setOnClickListener(v -> showPage(0));
        signalTab.setOnClickListener(v -> showPage(2));
        configTab.setOnClickListener(v -> showPage(1));
        bottomNav.addView(collectTab, weightWith(4));
        bottomNav.addView(signalTab, weightWith(4));
        bottomNav.addView(configTab, weightWith(4));
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        shell.addView(bottomNav, new LinearLayout.LayoutParams(-1, dp(72)));
        shell.setOnApplyWindowInsetsListener((view, insets) -> {
            int topInset;
            int bottomInset;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets systemBars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                topInset = systemBars.top;
                bottomInset = systemBars.bottom;
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
            }
            root.setPadding(dp(16), dp(14) + topInset, dp(16), dp(24));
            ViewGroup.LayoutParams navParams = bottomNav.getLayoutParams();
            navParams.height = dp(72) + bottomInset;
            bottomNav.setLayoutParams(navParams);
            bottomNav.setPadding(dp(8), dp(6), dp(8), dp(10) + bottomInset);
            return insets;
        });
        setContentView(shell);
        updateProfileAdapter();
        showPage(0);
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
            cancelAiAnalyzer();
            setAiStatus("监听已停止，AI 跟踪已取消。", false);
            connectButton.setText("开始监听");
            connectButton.setBackground(round(TEAL, 14));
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
            connectButton.setText("停止监听");
            connectButton.setBackground(round(ERROR, 14));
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
        if (currentFrameId.isEmpty()) {
            currentFrameId = frame.id;
        }
        if (aiEnabledCheck != null && aiEnabledCheck.isChecked() && frame.id.equalsIgnoreCase(currentFrameId)) {
            ensureAiAnalyzer();
            if (aiAnalyzer != null) aiAnalyzer.offer(aiSnapshot());
        }
        if (!frameRefreshScheduled) {
            frameRefreshScheduled = true;
            mainHandler.postDelayed(() -> {
                frameRefreshScheduled = false;
                refreshFrameRows();
            }, 120);
        }
    }

    @Override public void onStatus(String message) { setStatus(message, false); }
    @Override public void onError(String message) {
        setStatus(message, true);
        connectButton.setText("开始监听");
        connectButton.setBackground(round(TEAL, 14));
        session = null;
        bleSession = null;
        cancelAiAnalyzer();
        setAiStatus("连接已停止，AI 跟踪已取消。", true);
    }

    private void refreshFrameRows() {
        frameAdapter.notifyDataSetChanged();
        frameStats.setText(discovered.isEmpty()
                ? "尚未收到帧。连接适配器后，实时数据会出现在这里。"
                : "已发现 " + discovered.size() + " 个 CAN ID。点击一行查看详情。");
        if (!currentFrameId.isEmpty()) renderFrame();
    }

    private void renderFrame() {
        if (currentFrameId.isEmpty()) return;
        FrameAccumulator seen = discovered.get(currentFrameId);
        ProfileStore.EngineProfile profile = selectedProfile();
        ProfileStore.FrameDef frame = profile == null ? null : findFrame(profile, currentFrameId);
        if (selectedFrameLabel != null) {
            String sample = seen == null ? "等待样本" : seen.count + " 帧 · " + seen.last.hex();
            selectedFrameLabel.setText("0x" + currentFrameId + "   ·   " + sample);
        }
        if (aiLiveStatus != null && (aiAnalyzer == null || aiEnabledCheck == null || !aiEnabledCheck.isChecked())) {
            aiLiveStatus.setText("当前跟踪 0x" + currentFrameId + "。开启 AI 后按 12 秒节流分析。");
            aiLiveStatus.setTextColor(MUTED);
        }
        if (frameAdapter != null) frameAdapter.notifyDataSetChanged();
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
        if (profile == null) { toast("请先在配置页新建发动机配置"); return; }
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
        if (profile == null) { toast("请先在配置页新建发动机配置"); return; }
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
        start.setInputType(InputType.TYPE_CLASS_NUMBER);
        length.setInputType(InputType.TYPE_CLASS_NUMBER);
        shift.setInputType(InputType.TYPE_CLASS_NUMBER);
        width.setInputType(InputType.TYPE_CLASS_NUMBER);
        scale.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        offset.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        evidence.setSingleLine(false);
        evidence.setMinLines(2);
        evidence.setGravity(Gravity.TOP);
        enums.setSingleLine(false);
        enums.setMinLines(2);
        enums.setGravity(Gravity.TOP);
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
        box.addView(text("基础信息", 13, TEAL_DARK), margins(-1, -2, 0, 0, 0, 6));
        addDialogField(box, "信号名称", name, 52);
        addDialogField(box, "数值含义", meaning, 52);
        addDialogField(box, "单位（可选）", unit, 52);
        box.addView(text("位域算法", 13, TEAL_DARK), margins(-1, -2, 0, 12, 0, 6));
        addDialogField(box, "起始字节", start, 52);
        addDialogField(box, "字节长度", length, 52);
        addDialogField(box, "右移位数", shift, 52);
        addDialogField(box, "位宽", width, 52);
        addDialogField(box, "比例 scale", scale, 52);
        addDialogField(box, "偏移 offset", offset, 52);
        box.addView(little, new LinearLayout.LayoutParams(-1, dp(48)));
        box.addView(signed, new LinearLayout.LayoutParams(-1, dp(48)));
        box.addView(text("验证记录", 13, TEAL_DARK), margins(-1, -2, 0, 12, 0, 6));
        addDialogField(box, "验证依据", evidence, 88);
        addDialogField(box, "枚举值（每行 raw=含义）", enums, 88);
        ScrollView dialogScroll = new ScrollView(this);
        dialogScroll.addView(box);
        new android.app.AlertDialog.Builder(this).setTitle(existing == null ? "保存一个已验证信号" : "编辑已验证信号").setView(dialogScroll)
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
        LinearLayout box = new LinearLayout(this); box.setPadding(dp(18), dp(4), dp(18), 0); box.setOrientation(LinearLayout.VERTICAL);
        EditText name = edit("发动机名称，例如 Mazda MZR 2.5", "");
        EditText build = edit("年款 / PCM / 变速箱", "");
        addDialogField(box, "发动机名称", name, 52);
        addDialogField(box, "年款 / PCM / 变速箱（可选）", build, 52);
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

    private void setStatus(String message, boolean error) {
        if (status == null) return;
        status.setText(message);
        status.setTextColor(error ? ERROR : TEAL_DARK);
    }

    private void saveAiConfig() {
        if (aiBaseUrlEdit == null) return;
        aiConfig.baseUrl = value(aiBaseUrlEdit);
        String enteredKey = value(aiKeyEdit);
        if (!enteredKey.isEmpty()) aiConfig.apiKey = enteredKey;
        aiConfig.model = value(aiModelEdit);
        aiConfig.extraJson = value(aiExtraEdit);
        String error = aiConfig.validationError();
        if (!error.isEmpty()) {
            setAiStatus(error, true);
            toast(error);
            return;
        }
        aiConfig.save(this);
        getPreferences(MODE_PRIVATE).edit().putBoolean("ai_enabled", aiEnabledCheck.isChecked()).apply();
        if (aiAnalyzer != null) { aiAnalyzer.close(); aiAnalyzer = null; }
        setAiStatus("AI 配置已保存。监听报文后将按 12 秒节流策略自动分析。\n" + aiConfig.normalizedBaseUrl(), false);
        toast("AI 配置已保存");
    }

    private void testAiRequest() {
        saveAiConfig();
        if (!aiConfig.validationError().isEmpty()) return;
        ensureAiAnalyzer();
        if (aiAnalyzer != null) {
            aiAnalyzer.offer("这是一次连接测试。请回复：AI 接口已连通，并用一句话说明你会如何分析 CAN 报文。\n\n当前应用：CAN Signal Lab");
        }
    }

    private void ensureAiAnalyzer() {
        if (aiAnalyzer != null) return;
        String error = aiConfig.validationError();
        if (!error.isEmpty()) {
            setAiStatus(error, true);
            return;
        }
        aiAnalyzer = new AiAnalyzer(aiConfig, new AiAnalyzer.Listener() {
            @Override public void onResult(String result) {
                if (aiResult != null) aiResult.setText(result);
                if (aiLiveResult != null) aiLiveResult.setText(result);
                setAiStatus("AI 已更新当前 ID 的未验证候选", false);
            }
            @Override public void onStatus(String message) {
                setAiStatus(message, false);
            }
            @Override public void onError(String message) {
                setAiStatus("AI 请求失败：" + message, true);
            }
        });
    }

    private void cancelAiAnalyzer() {
        if (aiAnalyzer != null) {
            aiAnalyzer.close();
            aiAnalyzer = null;
        }
    }

    private void analyzeCurrentFrame() {
        if (currentFrameId.isEmpty() || !discovered.containsKey(currentFrameId)) {
            toast("请先从实时帧列表选择一个 CAN ID");
            return;
        }
        String error = aiConfig.validationError();
        if (!error.isEmpty()) {
            setAiStatus(error + "。请先到配置页保存。", true);
            showPage(1);
            return;
        }
        ensureAiAnalyzer();
        if (aiAnalyzer != null) aiAnalyzer.offer(aiSnapshot());
    }

    private void setAiStatus(String message, boolean error) {
        if (aiStatus != null) {
            aiStatus.setText(message);
            aiStatus.setTextColor(error ? ERROR : TEAL_DARK);
        }
        if (aiLiveStatus != null) {
            aiLiveStatus.setText(message);
            aiLiveStatus.setTextColor(error ? ERROR : TEAL_DARK);
        }
    }

    private String aiSnapshot() {
        StringBuilder context = new StringBuilder();
        ProfileStore.EngineProfile profile = selectedProfile();
        context.append("发动机配置：").append(profile == null ? "未选择" : profile.label()).append('\n');
        FrameAccumulator item = discovered.get(currentFrameId);
        context.append("当前 CAN ID：0x").append(currentFrameId).append('\n');
        if (item == null || item.last == null) return context.append("暂无样本。\n").toString();
        context.append("样本数：").append(item.count).append("，估计频率：").append(item.frequency())
                .append("，变化掩码：0x").append(String.format(Locale.US, "%02X", item.changedMask & 0xFF)).append('\n');
        context.append("最近样本（relative_ms, hex）：\n");
        ArrayList<CanFrame> samples = item.sampleWindow(16);
        long firstTime = samples.isEmpty() ? item.last.time : samples.get(0).time;
        for (CanFrame sample : samples) {
            context.append(Math.max(0, sample.time - firstTime)).append(", ").append(sample.hex()).append('\n');
        }
        if (profile != null) {
            context.append("已保存的报文含义和信号：\n");
            ProfileStore.FrameDef frame = findFrame(profile, currentFrameId);
            if (frame != null) {
                context.append("0x").append(frame.id).append(" ").append(frame.meaning).append(" length=").append(frame.length).append('\n');
                for (ProfileStore.SignalDef signal : frame.signals) {
                    context.append("  - ").append(signal.name).append(" ").append(signal.meaning).append(" ").append(signal.algorithm()).append('\n');
                }
            }
        }
        return context.toString();
    }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private String deviceName(BluetoothDevice d) { try { return d.getName() == null ? "未命名 ELM327" : d.getName(); } catch (SecurityException ex) { return "蓝牙设备"; } }
    private String value(EditText field) { return field.getText().toString().trim(); }
    private int intValue(EditText field, int fallback, int min, int max) { try { return Math.max(min, Math.min(max, Integer.parseInt(value(field)))); } catch (Exception ex) { return fallback; } }
    private double doubleValue(EditText field, double fallback) { try { return Double.parseDouble(value(field)); } catch (Exception ex) { return fallback; } }
    private String safeFileName(String value) { return value.replaceAll("[^a-zA-Z0-9一-龥._-]+", "_"); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setFontFeatureSettings("kern");
        t.setPadding(0, dp(3), 0, dp(3));
        return t;
    }
    private TextView eyebrow(String value) {
        TextView t = text(value.toUpperCase(Locale.ROOT), 11, TEAL_DARK);
        t.setTypeface(null, 1);
        t.setLetterSpacing(0.08f);
        t.setPadding(0, 0, 0, dp(8));
        return t;
    }
    private EditText edit(String hint, String value) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(15);
        e.setTextColor(INK);
        e.setHintTextColor(MUTED);
        e.setSingleLine(hint.indexOf("枚举") < 0 && hint.indexOf("依据") < 0);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setBackground(fieldBackground());
        return e;
    }
    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTypeface(null, 1);
        b.setMinHeight(dp(46));
        b.setMinimumHeight(dp(46));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setTextColor(primary ? Color.WHITE : INK);
        b.setBackground(round(primary ? TEAL : SURFACE_ALT, 14));
        b.setStateListAnimator(null);
        return b;
    }
    private Button segmentButton(String label, boolean selected) {
        Button b = button(label, false);
        b.setTextColor(selected ? TEAL_DARK : MUTED);
        b.setBackground(round(selected ? SURFACE : Color.TRANSPARENT, 12));
        b.setMinHeight(dp(42));
        b.setMinimumHeight(dp(42));
        return b;
    }
    private Button bottomTab(String label, boolean selected) {
        Button b = button(label, false);
        b.setTextSize(13);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(56));
        b.setMinimumHeight(dp(56));
        b.setContentDescription(label + "页");
        b.setSelected(selected);
        styleTab(b, selected);
        return b;
    }
    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    private LinearLayout card(int color, int radius) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackground(round(color, radius));
        return layout;
    }
    private LinearLayout fieldBlock(String label, View field) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        TextView caption = text(label, 12, MUTED);
        caption.setTypeface(null, 1);
        block.addView(caption, new LinearLayout.LayoutParams(-1, -2));
        block.addView(field, new LinearLayout.LayoutParams(-1, dp(52)));
        return block;
    }
    private void addDialogField(LinearLayout parent, String label, EditText field, int height) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        TextView caption = text(label, 12, MUTED);
        caption.setTypeface(null, 1);
        block.addView(caption, new LinearLayout.LayoutParams(-1, -2));
        block.addView(field, new LinearLayout.LayoutParams(-1, dp(height)));
        parent.addView(block, margins(-1, -2, 0, 0, 0, 8));
    }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }
    private GradientDrawable fieldBackground() {
        GradientDrawable drawable = round(BG, 12);
        drawable.setStroke(dp(1), LINE);
        return drawable;
    }
    private LinearLayout.LayoutParams margins(int width, int height, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height < 0 ? height : dp(height));
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }
    private LinearLayout.LayoutParams weight() { return weightWith(0); }
    private LinearLayout.LayoutParams weightWith(int rightMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMargins(0, 0, dp(rightMargin), 0);
        return params;
    }
    private LinearLayout.LayoutParams full() { return new LinearLayout.LayoutParams(-1, -2); }
    private void showPage(int page) {
        if (collectPage == null) return;
        collectPage.setVisibility(page == 0 ? View.VISIBLE : View.GONE);
        configPage.setVisibility(page == 1 ? View.VISIBLE : View.GONE);
        signalPage.setVisibility(page == 2 ? View.VISIBLE : View.GONE);
        styleTab(collectTab, page == 0);
        styleTab(configTab, page == 1);
        styleTab(signalTab, page == 2);
        if (contentScroll != null) contentScroll.post(() -> contentScroll.scrollTo(0, 0));
    }
    private void styleTab(Button tab, boolean selected) {
        if (tab == null) return;
        tab.setSelected(selected);
        tab.setTextColor(selected ? TEAL_DARK : MUTED);
        tab.setBackground(round(selected ? SURFACE_ALT : Color.TRANSPARENT, 12));
    }

    @Override protected void onDestroy() {
        stopBleScan();
        mainHandler.removeCallbacksAndMessages(null);
        cancelAiAnalyzer();
        if (session != null) session.stop();
        if (bleSession != null) bleSession.stop();
        super.onDestroy();
    }

    private final class FrameAdapter extends BaseAdapter {
        @Override public int getCount() { return discovered.size(); }
        @Override public FrameAccumulator getItem(int position) { return new ArrayList<>(discovered.values()).get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            FrameAccumulator item = getItem(position);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            row.setBackground(round(item.id.equalsIgnoreCase(currentFrameId) ? SURFACE_ALT : BG, 14));
            TextView top = text("0x" + item.id, 16, INK);
            top.setTypeface(null, 1);
            row.addView(top);
            TextView meta = text(item.count + " 帧   ·   " + item.frequency() + "   ·   " + item.last.data.length + " bytes", 12, MUTED);
            row.addView(meta);
            TextView payload = text(item.last.hex(), 12, TEAL_DARK);
            payload.setTypeface(android.graphics.Typeface.MONOSPACE);
            row.addView(payload);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.setMargins(0, 0, 0, dp(8));
            row.setLayoutParams(params);
            return row;
        }
    }

    private static final class FrameAccumulator {
        final String id; int count; long lastTime; long period; CanFrame last; int changedMask;
        final ArrayDeque<CanFrame> history = new ArrayDeque<>();
        FrameAccumulator(CanFrame frame) { id = frame.id; add(frame); }
        void add(CanFrame frame) {
            if (last != null) {
                period = period == 0 ? frame.time - last.time : (period * 7 + frame.time - last.time) / 8;
                int length = Math.min(last.data.length, frame.data.length);
                for (int i = 0; i < length; i++) changedMask |= (last.data[i] ^ frame.data[i]) & 0xFF;
            }
            last = frame; lastTime = frame.time; count++;
            history.addLast(frame);
            while (history.size() > 64) history.removeFirst();
        }
        ArrayList<CanFrame> sampleWindow(int max) {
            ArrayList<CanFrame> values = new ArrayList<>(history);
            if (values.size() <= max) return values;
            ArrayList<CanFrame> sampled = new ArrayList<>();
            for (int i = 0; i < max; i++) sampled.add(values.get(i * (values.size() - 1) / (max - 1)));
            return sampled;
        }
        String frequency() { return period == 0 ? "等待频率" : String.format(Locale.US, "%.1f Hz", 1000.0 / Math.max(1, period)); }
        String label() { return "0x" + id + " · " + count + "帧 · " + frequency() + " · " + last.hex(); }
    }

    private abstract static class SimpleItemSelectedListener implements android.widget.AdapterView.OnItemSelectedListener {
        @Override public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
            onItemSelected(position);
        }
        @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        abstract void onItemSelected(int position);
    }
}
