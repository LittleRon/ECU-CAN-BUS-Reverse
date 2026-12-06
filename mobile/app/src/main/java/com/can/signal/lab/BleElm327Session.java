package com.can.signal.lab;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class BleElm327Session {
    interface Listener {
        void onFrame(CanFrame frame);
        void onStatus(String status);
        void onError(String message);
    }

    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final UUID VLINKER_SERVICE = UUID.fromString("000018f0-0000-1000-8000-00805f9b34fb");
    private static final UUID VLINKER_NOTIFY = UUID.fromString("00002af0-0000-1000-8000-00805f9b34fb");
    private static final UUID VLINKER_WRITE = UUID.fromString("00002af1-0000-1000-8000-00805f9b34fb");
    private static final UUID FFF0_SERVICE = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb");
    private static final UUID FFF1_NOTIFY = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb");
    private static final UUID FFF2_WRITE = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb");
    private static final UUID FFE0_SERVICE = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    private static final UUID FFE1_SHARED = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final UUID NUS_SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID NUS_WRITE = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID NUS_NOTIFY = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    private static final UUID IOS_VLINK_SERVICE = UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2");
    private static final UUID IOS_VLINK_SHARED = UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Context context;
    private final BluetoothDevice device;
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Queue<String> commands = new ArrayDeque<>();
    private final StringBuilder lineBuffer = new StringBuilder();
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeCharacteristic;
    private BluetoothGattCharacteristic notifyCharacteristic;
    private boolean writeInProgress;
    private int discoveryAttempts;

    BleElm327Session(Context context, BluetoothDevice device, Listener listener) {
        this.context = context.getApplicationContext();
        this.device = device;
        this.listener = listener;
    }

    void start() {
        if (running.getAndSet(true)) return;
        publish("正在连接 BLE " + safeName() + "…");
        try {
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) fail("BLE GATT 连接对象创建失败");
        } catch (SecurityException ex) {
            fail("没有 BLE 附近设备权限");
        } catch (Exception ex) {
            fail("BLE 连接失败：" + message(ex));
        }
    }

    void stop() {
        running.set(false);
        MAIN.post(() -> {
            if (gatt != null) {
                try { gatt.disconnect(); } catch (Exception ignored) { }
                try { gatt.close(); } catch (Exception ignored) { }
                gatt = null;
            }
        });
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt current, int status, int newState) {
            if (!running.get()) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("BLE 连接状态错误：" + status);
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                discoveryAttempts = 0;
                publish("BLE 已连接，正在发现 UART 服务");
                MAIN.postDelayed(() -> {
                    try { current.discoverServices(); } catch (SecurityException ex) { fail("没有 BLE 服务访问权限"); }
                }, 250);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("BLE 设备已断开");
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt current, int status) {
            if (!running.get()) return;
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("BLE 服务发现失败：" + status); return; }
            if (current.getServices().isEmpty() && discoveryAttempts++ < 2) {
                publish("BLE 服务列表为空，正在重试服务发现…");
                MAIN.postDelayed(() -> {
                    try { current.discoverServices(); } catch (SecurityException ex) { fail("没有 BLE 服务访问权限"); }
                }, 350);
                return;
            }
            if (!selectCharacteristics(current)) {
                fail("未找到兼容的 BLE UART 特征。已尝试常见 UART 与 Vgate 服务，并按特征属性自动识别。已发现：" + describeServices(current));
                return;
            }
            publish("已识别 BLE UART 特征：通知 " + shortUuid(notifyCharacteristic.getUuid())
                    + "，写入 " + shortUuid(writeCharacteristic.getUuid()));
            try {
                if (!current.setCharacteristicNotification(notifyCharacteristic, true)) {
                    fail("BLE 通知订阅失败");
                    return;
                }
                BluetoothGattDescriptor descriptor = notifyCharacteristic.getDescriptor(CCCD);
                if (descriptor == null) { fail("BLE 通知特征缺少 CCCD"); return; }
                boolean indication = (notifyCharacteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                        && (notifyCharacteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
                descriptor.setValue(indication ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                        : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                if (!current.writeDescriptor(descriptor)) { fail("BLE CCCD 写入失败"); return; }
                publish("BLE UART 已就绪，初始化 ELM327 只听模式");
            } catch (SecurityException ex) { fail("没有 BLE 特征写入权限"); }
        }

        @Override public void onDescriptorWrite(BluetoothGatt current, BluetoothGattDescriptor descriptor, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("BLE 通知订阅被拒绝：" + status); return; }
            enqueueInitialization();
        }

        @Override public void onCharacteristicWrite(BluetoothGatt current, BluetoothGattCharacteristic characteristic, int status) {
            if (!writeInProgress) return;
            writeInProgress = false;
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("BLE 写入 ELM327 失败：" + status); return; }
            MAIN.postDelayed(BleElm327Session.this::writeNext, 110);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt current, BluetoothGattCharacteristic characteristic) {
            consume(characteristic.getValue());
        }

        @Override public void onCharacteristicChanged(BluetoothGatt current, BluetoothGattCharacteristic characteristic, byte[] value) {
            consume(value);
        }
    };

    private boolean selectCharacteristics(BluetoothGatt current) {
        if (bindKnown(current, VLINKER_SERVICE, VLINKER_NOTIFY, VLINKER_WRITE)) return true;
        if (bindKnown(current, FFF0_SERVICE, FFF1_NOTIFY, FFF2_WRITE)) return true;
        if (bindKnown(current, FFE0_SERVICE, FFE1_SHARED, FFE1_SHARED)) return true;
        if (bindKnown(current, NUS_SERVICE, NUS_NOTIFY, NUS_WRITE)) return true;
        if (bindKnown(current, IOS_VLINK_SERVICE, IOS_VLINK_SHARED, IOS_VLINK_SHARED)) return true;

        // Some clones use a vendor-specific service UUID. If the service exposes
        // the normal UART properties, bind it as a last-resort fallback.
        for (android.bluetooth.BluetoothGattService service : current.getServices()) {
            BluetoothGattCharacteristic write = null;
            BluetoothGattCharacteristic notify = null;
            for (BluetoothGattCharacteristic item : service.getCharacteristics()) {
                int properties = item.getProperties();
                if (notify == null && (properties & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) notify = item;
                if (write == null && (properties & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) write = item;
            }
            if (write != null && notify != null) {
                writeCharacteristic = write;
                notifyCharacteristic = notify;
                return true;
            }
        }
        // A few adapters expose the TX and RX characteristics in separate
        // vendor services. Keep a final cross-service fallback for them.
        BluetoothGattCharacteristic crossServiceWrite = null;
        BluetoothGattCharacteristic crossServiceNotify = null;
        for (android.bluetooth.BluetoothGattService service : current.getServices()) {
            for (BluetoothGattCharacteristic item : service.getCharacteristics()) {
                int properties = item.getProperties();
                if (crossServiceNotify == null && (properties & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                        | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) crossServiceNotify = item;
                if (crossServiceWrite == null && (properties & (BluetoothGattCharacteristic.PROPERTY_WRITE
                        | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) crossServiceWrite = item;
            }
        }
        if (crossServiceWrite != null && crossServiceNotify != null) {
            writeCharacteristic = crossServiceWrite;
            notifyCharacteristic = crossServiceNotify;
            return true;
        }
        return false;
    }

    private boolean bindKnown(BluetoothGatt current, UUID serviceId, UUID notifyId, UUID writeId) {
        android.bluetooth.BluetoothGattService service = current.getService(serviceId);
        if (service == null) return false;
        BluetoothGattCharacteristic notify = service.getCharacteristic(notifyId);
        BluetoothGattCharacteristic write = service.getCharacteristic(writeId);
        if (notify == null || write == null) return false;
        int notifyProperties = notify.getProperties();
        int writeProperties = write.getProperties();
        if ((notifyProperties & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) == 0) return false;
        if ((writeProperties & (BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) == 0) return false;
        writeCharacteristic = write;
        notifyCharacteristic = notify;
        return true;
    }

    private String describeServices(BluetoothGatt current) {
        StringBuilder out = new StringBuilder();
        int serviceCount = 0;
        for (android.bluetooth.BluetoothGattService service : current.getServices()) {
            if (serviceCount++ > 0) out.append(" | ");
            out.append(shortUuid(service.getUuid())).append(':');
            int characteristicCount = 0;
            for (BluetoothGattCharacteristic item : service.getCharacteristics()) {
                if (characteristicCount++ > 0) out.append(',');
                out.append(shortUuid(item.getUuid())).append('(').append(propertyFlags(item.getProperties())).append(')');
                if (characteristicCount >= 6) { out.append("…"); break; }
            }
            if (serviceCount >= 6) { out.append(" …"); break; }
        }
        return out.length() == 0 ? "无 GATT 服务" : out.toString();
    }

    private String shortUuid(UUID uuid) {
        String value = uuid.toString().toLowerCase(java.util.Locale.US);
        String base = "-0000-1000-8000-00805f9b34fb";
        return value.endsWith(base) ? value.substring(4, 8).toUpperCase(java.util.Locale.US) : value;
    }

    private String propertyFlags(int properties) {
        StringBuilder out = new StringBuilder();
        if ((properties & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) out.append('N');
        if ((properties & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) out.append('I');
        if ((properties & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) out.append('W');
        if ((properties & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) out.append('w');
        return out.length() == 0 ? "-" : out.toString();
    }

    private void enqueueInitialization() {
        synchronized (commands) {
            commands.clear();
            commands.addAll(Arrays.asList("ATE0", "ATL0", "ATS1", "ATH1", "ATCAF0", "ATSP6", "ATCSM1", "ATMA"));
        }
        writeNext();
    }

    private void writeNext() {
        if (!running.get() || writeInProgress || writeCharacteristic == null || gatt == null) return;
        String command;
        synchronized (commands) { command = commands.poll(); }
        if (command == null) return;
        writeInProgress = true;
        try {
            byte[] bytes = (command + "\r").getBytes(StandardCharsets.US_ASCII);
            boolean withResponse = (writeCharacteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0;
            writeCharacteristic.setWriteType(withResponse ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            writeCharacteristic.setValue(bytes);
            if (!gatt.writeCharacteristic(writeCharacteristic)) {
                writeInProgress = false;
                fail("BLE 适配器未接受命令 " + command);
            }
        } catch (SecurityException ex) {
            writeInProgress = false;
            fail("没有 BLE 命令写入权限");
        }
    }

    private void consume(byte[] bytes) {
        if (!running.get() || bytes == null) return;
        String chunk = new String(bytes, StandardCharsets.US_ASCII);
        synchronized (lineBuffer) {
            lineBuffer.append(chunk);
            for (int i = 0; i < lineBuffer.length(); i++) {
                char c = lineBuffer.charAt(i);
                if (c != '\r' && c != '\n') continue;
                String line = lineBuffer.substring(0, i);
                int remove = i + 1;
                while (remove < lineBuffer.length() && (lineBuffer.charAt(remove) == '\r' || lineBuffer.charAt(remove) == '\n')) remove++;
                lineBuffer.delete(0, remove);
                i = -1;
                CanFrame frame = CanFrame.parse(line);
                if (frame != null) MAIN.post(() -> listener.onFrame(frame));
            }
        }
    }

    private String safeName() {
        try { return device.getName() == null ? device.getAddress() : device.getName(); }
        catch (SecurityException ex) { return "BLE 适配器"; }
    }
    private String message(Exception ex) { return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(); }
    private void publish(String status) { MAIN.post(() -> listener.onStatus(status)); }
    private void fail(String message) { MAIN.post(() -> listener.onError(message)); stop(); }
}
