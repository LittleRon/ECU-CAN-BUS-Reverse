# CAN Signal Lab Mobile

Android companion for incremental CAN reverse engineering with classic Bluetooth SPP and BLE UART ELM327 adapters.

## What is included

- Reads paired classic Bluetooth ELM327 devices without requiring a COM port.
- Scans BLE UART devices and recognizes common 18F0/2AF0/2AF1, FFF0, FFE0, and Nordic UART layouts by characteristic UUIDs and properties, with a vendor-service property fallback.
- Initializes the adapter for passive monitor mode and parses standard ELM raw lines such as 201 8 12 34.
- Shows every observed CAN ID, sample count, estimated frequency, and latest payload.
- Creates separate engine profiles, such as Mazda MZR 2.5 · LF-VE · 2008.
- Saves a CAN ID meaning and one or more signal definitions. Each signal keeps byte range, endian, shift, width, signedness, scale, offset, unit, enums, and verification evidence.
- Stores profiles in Android private storage and exports/imports one JSON profile at a time.
- Tracks the currently selected CAN ID with a throttled, read-only AI analysis window. Results are displayed as unverified candidates and are never written directly into verified signals.
- Supports OpenAI-compatible `Base URL`, model name, API key, and additional JSON request fields. HTTPS endpoints and loopback HTTP endpoints are accepted. The API key is encrypted with Android Keystore and is not included in profile JSON exports.

## Phone setup

1. For classic Bluetooth, pair the ELM327 in Android Bluetooth settings. Cheap adapters usually use PIN 1234 or 0000. For BLE, leave the adapter powered and use the BLE UART scan mode.
2. Turn the vehicle ignition on and connect the adapter.
3. Open the app, grant Nearby devices permission, choose either 经典蓝牙 SPP or BLE UART, refresh or scan, choose the adapter, then tap 开始只听.
4. Wait until CAN IDs appear. Tap an ID, write its meaning, and tap 保存 CAN ID.
5. Use 添加信号算法 for each field you have cross-checked with a tachometer, diagnostic tool, known actuator state, or another independent measurement.
6. Export the engine JSON after each meaningful batch. Import it on another phone or desktop tooling later.
7. Open 配置 → AI 工作台, enter the compatible endpoint, model, optional API key, and extra JSON fields such as `{"temperature":0.2,"max_tokens":500}`. Save and use 测试请求 before enabling automatic tracking. Select one CAN ID on the collection screen to scope the sample window sent to the model.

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

If a BLE device is found but GATT binding fails, the error now includes the discovered service and characteristic UUIDs. Compare those values with a generic inspector such as nRF Connect. A common Vgate/vLinker layout is service `18F0`, notify `2AF0`, and write `2AF1`. A new vendor layout can usually be supported by adding its UUID mapping to `BleElm327Session`.
