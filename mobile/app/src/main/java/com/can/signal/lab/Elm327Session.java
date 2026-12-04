package com.can.signal.lab;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class Elm327Session {
    interface Listener {
        void onFrame(CanFrame frame);
        void onStatus(String status);
        void onError(String message);
    }

    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private final BluetoothDevice device;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean running = new AtomicBoolean(false);
    private BluetoothSocket socket;

    Elm327Session(BluetoothDevice device, Listener listener) {
        this.device = device;
        this.listener = listener;
    }

    void start() {
        if (running.getAndSet(true)) return;
        new Thread(() -> {
            try {
                publish("正在连接 " + safeName() + "…");
                try {
                    socket = device.createRfcommSocketToServiceRecord(SPP);
                    socket.connect();
                } catch (IOException first) {
                    closeSocket();
                    socket = device.createInsecureRfcommSocketToServiceRecord(SPP);
                    socket.connect();
                }
                publish("已连接，初始化 ELM327 只听模式");
                OutputStream out = socket.getOutputStream();
                send(out, "ATE0");
                send(out, "ATL0");
                send(out, "ATS1");
                send(out, "ATH1");
                send(out, "ATCAF0");
                send(out, "ATSP6");
                send(out, "ATCSM1");
                send(out, "ATMA");
                readLoop(socket.getInputStream());
            } catch (Exception ex) {
                if (running.get()) fail("连接失败：" + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            } finally {
                running.set(false);
                closeSocket();
                publish("已停止");
            }
        }, "elm327-connect").start();
    }

    void stop() {
        running.set(false);
        closeSocket();
    }

    private void readLoop(InputStream input) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.US_ASCII));
        String line;
        while (running.get() && (line = reader.readLine()) != null) {
            CanFrame frame = CanFrame.parse(line);
            if (frame != null) main.post(() -> listener.onFrame(frame));
        }
    }

    private void send(OutputStream out, String command) throws IOException {
        out.write((command + "\r").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        try { Thread.sleep(100); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    private String safeName() {
        try { return device.getName() == null ? device.getAddress() : device.getName(); }
        catch (SecurityException ex) { return "蓝牙适配器"; }
    }

    private void publish(String status) { main.post(() -> listener.onStatus(status)); }
    private void fail(String message) { main.post(() -> listener.onError(message)); }

    private synchronized void closeSocket() {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) { }
        socket = null;
    }
}
