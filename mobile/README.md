# CAN Signal Lab Mobile

Android companion for incremental CAN reverse engineering with classic Bluetooth SPP and BLE UART ELM327 adapters.

## What is included

- Reads paired classic Bluetooth ELM327 devices without requiring a COM port.
- Scans BLE UART devices and recognizes common FFF0, FFE0, and Nordic UART layouts by characteristic properties.
- Initializes the adapter for passive monitor mode and parses standard ELM raw lines such as 201 8 12 34.
- Shows every observed CAN ID, sample count, estimated frequency, and latest payload.
- Creates separate engine profiles, such as Mazda MZR 2.5 · LF-VE · 2008.
- Saves a CAN ID meaning and one or more signal definitions. Each signal keeps byte range, endian, shift, width, signedness, scale, offset, unit, enums, and verification evidence.
- Stores profiles in Android private storage and exports/imports one JSON profile at a time.

## Phone setup

1. For classic Bluetooth, pair the ELM327 in Android Bluetooth settings. Cheap adapters usually use PIN 1234 or 0000. For BLE, leave the adapter powered and use the BLE UART scan mode.
2. Turn the vehicle ignition on and connect the adapter.
3. Open the app, grant Nearby devices permission, choose either 经典蓝牙 SPP or BLE UART, refresh or scan, choose the adapter, then tap 开始只听.
4. Wait until CAN IDs appear. Tap an ID, write its meaning, and tap 保存 CAN ID.
5. Use 添加信号算法 for each field you have cross-checked with a tachometer, diagnostic tool, known actuator state, or another independent measurement.
6. Export the engine JSON after each meaningful batch. Import it on another phone or desktop tooling later.

## Reverse-engineering workflow

- First collect a stable baseline with the engine off, ignition on, idle, and a short drive. Note which IDs change.
- Change one condition at a time, such as engine speed, coolant temperature, pedal position, gear, or lights. Compare the latest payload and frequency.
- Add a signal only after recording the test condition in 验证依据. Keep the raw integer and physical-value formula explicit.
- For a signal with raw × scale + offset, fill 比例 and 偏移. For a flag, use width 1 and add enum lines such as 0=未激活 and 1=激活.

## Build

Open the project in Android Studio with JDK 17, install Android SDK Platform 35 and Build Tools, then run:

    .\gradlew.bat assembleDebug

The debug APK will be under app/build/outputs/apk/debug/.

This workspace does not include an Android SDK or Gradle distribution, so the source project is ready for Android Studio or CI build. The desktop app remains available in the sibling outputs folder.

## Adapter scope

The transport layer recognizes common OBDII, ELM327, Vgate, FFF0, FFE0, and Nordic UART devices. BLE adapters with a proprietary GATT layout may still need a device-specific mapping. The saved profile JSON is independent of transport.
