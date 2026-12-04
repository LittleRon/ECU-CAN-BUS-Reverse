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
import java.util.List;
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
    private static final UUID[] SERVICES = {
            UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    };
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
            if (!selectCharacteristics(current)) {
                fail("未找到兼容的 BLE UART 特征。已尝试 FFF0、FFE0 和 Nordic UART");
                return;
            }
            try {
                if (!current.setCharacteristicNotification(notifyCharacteristic, true)) {
                    fail("BLE 通知订阅失败");
                    return;
                }
                BluetoothGattDescriptor descriptor = notifyCharacteristic.getDescriptor(CCCD);
                if (descriptor == null) { fail("BLE 通知特征缺少 CCCD"); return; }
                descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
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
    };

    private boolean selectCharacteristics(BluetoothGatt current) {
        for (UUID serviceId : SERVICES) {
            android.bluetooth.BluetoothGattService service = current.getService(serviceId);
            if (service == null) continue;
            BluetoothGattCharacteristic write = null;
            BluetoothGattCharacteristic notify = null;
            List<BluetoothGattCharacteristic> characteristics = service.getCharacteristics();
            for (BluetoothGattCharacteristic item : characteristics) {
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
        return false;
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
