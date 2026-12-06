# ECU CAN BUS Reverse

汽车 CAN 总线逆向工程的配套源码，包含桌面端与移动端两个项目。

## 目录结构

| 目录 | 项目 | 说明 |
| --- | --- | --- |
| `desktop/` | CAN Signal Lab 2 | Windows 桌面程序（C# / WPF），采集、解释和复用汽车 CAN 广播帧，支持经典蓝牙 SPP 与 BLE 直连 ELM327 适配器、模拟数据、帧证据分析、信号笔记与日志回放。详见 `desktop/README.md`。 |
| `mobile/` | CAN Signal Lab Mobile | Android 配套应用（Java / Gradle），通过经典蓝牙 SPP 与 BLE UART 连接 ELM327 适配器，被动监听 CAN 报文并展示各 CAN ID 的出现次数、估算频率与最新载荷，支持针对当前 CAN ID 的 OpenAI 兼容 AI 实时跟踪解析。详见 `mobile/README.md`。 |

## 构建

- 桌面端：Windows 上运行 `desktop/Build.ps1`。
- 移动端：Android 项目中运行 `mobile/gradlew`（或参考 `mobile/Build-Android.ps1`）。
