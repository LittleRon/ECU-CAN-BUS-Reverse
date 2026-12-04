# CAN Signal Lab 2 使用指南

CAN Signal Lab 是 Windows 桌面程序，用来采集、解释和复用汽车 CAN 广播帧。双击 `CAN-Signal-Lab-2.exe`。建议使用 Windows 11 x64 或 Windows 10 22H2 x64，需 .NET Framework 4.8 或更新版本。解码、绘图、车型库和日志管理可离线使用。

## 蓝牙直连笔记本

- **经典蓝牙（SPP/RFCOMM）**。先在 Windows 蓝牙设置中配对已供电的 ELM327，再在程序选择 **ELM327 经典蓝牙 → 选择蓝牙设备 → 开始只听**。列表显示系统已配对的经典蓝牙设备，请核对适配器名称。程序直接打开适配器的 SPP 服务，无需指定 COM 口。
- **低功耗蓝牙（BLE）**。在程序选择 **ELM327 低功耗蓝牙 → 选择蓝牙设备**，扫描约 5 秒。选中适配器并点 **开始只听**。如系统或适配器要求确认配对，按设备说明操作。当前支持 FFF0（FFF2 写、FFF1 通知）、FFE0（FFE1）和 Nordic UART 服务，其他私有 GATT 布局需按具体型号适配。
- 连接前退出占用设备的诊断软件或手机应用。如果能连蓝牙却收不到帧，先确认车辆点火、适配器支持 `AT CSM1` 与 `AT MA`，以及适配器实际接入的总线。如果适配器通过驱动呈现虚拟 COM 口，也可选择 **ELM327 串口**。

## 用模拟数据验证操作

1. 点 **模拟数据**。左侧按总线通道和 CAN ID 列出帧数、近期中位间隔、最新载荷。点选 HS-CAN 的 `0x201`，查看转速候选曲线。
2. 在 **帧证据** 查看最近 35 帧和变化位掩码。掩码中为 1 的位曾在相邻帧间变化。右侧曲线最多保留所选 ID 最近 400 帧，导出的 CSV 保留已记录的全部帧。
3. 在 **信号笔记** 写候选含义和单位。输入独立读数或工况，比如 `稳定 2000 rpm`，然后点 **标记当前帧**。该标记会保留点击时的时间与载荷。完成复验后可显式改为 **已验证**。
4. 点 **导出原始帧** 保存 CSV，点 **导出笔记** 保存含解码参数、标记和最新 AI 假设的 JSON。日志可重新导入，也可以按时间实时回放。回放只在软件内读取文件。

## 通过 OBD 接入实车

| 界面选项 | 所需适配器 | 支持的实车模式 |
|---|---|---|
| ELM327 串口 | Windows 中有 COM 口，并支持 ELM 的原始帧格式和静默监控命令 | 标准 11 位 ID，500 kbit/s。串口速率按设备设置，常见选项是 38400 或 115200。 |
| ELM327 经典蓝牙／低功耗蓝牙 | SPP 经典蓝牙设备或支持上述 BLE UART 的 ELM 兼容设备 | 标准 11 位 ID，500 kbit/s。蓝牙模式不需要填写串口速率。 |
| SLCAN（Lawicel） | 暴露 COM 口、支持 `L` 且会确认命令的 SLCAN 固件，配合正确的 OBD 转接线 | 500 或 125 kbit/s，支持经典 CAN 的 11 位及 29 位 ID。 |

选择 COM 口、串口波特率和适用的 CAN 速率后点 **开始只听**。串口波特率和车辆 CAN 速率分别设置。使用目标车型电路图确认 OBD 插座与实际总线通道的对应关系。若需要 MS-CAN，适配器和转接线也要能接到相应线路。部分低速或兼容性较差的 ELM 适配器会报告缓冲区满或不支持静默设置。原始帧日志记录的是电脑收到帧的时间，串口拥塞会影响测得的周期。界面显示应用队列丢弃数量，适配器内部丢帧数取决于硬件，通常无法从串口日志得知。

实车采集自动写到 `%LOCALAPPDATA%\CANSignalLab\Captures`。程序一次连接一个采集通道。支持导入该程序的 CSV、经典 CAN 的 candump 文本或日志，以及 SavvyCAN 原生 CSV 的经典 CAN 数据行。没有时间戳的 candump 文本按 10 ms 的固定间隔回放。Wi-Fi 透传、厂商专有 USB 驱动接口和 CAN FD 暂无适配。

该程序分析 **CAN 仲裁 ID 和广播载荷**。如需 OBD-II PID 的参考值，可用单独的诊断仪读取并通过标记记录。当导入的文件含诊断请求或响应时，程序会按普通 CAN 帧展示其载荷。

## 解码字段

选择起始字节和长度后，程序按所选端序组合字节，再右移、保留指定位宽、可选按补码解释，最后计算 `物理值 = 原始值 × 比例 + 偏移`。位宽留空时取右移后的全部位。可选择 1 至 4 个连续字节。

Mazda 预设只用于快速验证。默认 `0x201` 为大端 `b0–b1 × 0.25`，可与诊断仪转速对齐。默认 `0x420` 为 `b0 − 40`，可与冷启动至暖机期间的冷却液温度曲线对齐。

## 建立可复用的车型预设

1. 点 **车型库 → 新建车型**。可填写年款、市场、发动机、变速箱和 PCM 标定，以区分同车型下的不同版本。在采集界面上方选择对应的车型。
2. 选中一个 CAN ID，在上方调整解码参数。在 **信号笔记** 标出独立参考读数及验证工况。经过复验后，前往 **车型信号 → 保存当前算法为已验证**。
3. 填写报文含义、信号名称、工程含义、单位及验证依据。可用每行一个 `原始整数=含义` 记录枚举，例如 `0=未踩下`、`1=已踩下`。每个 ID 可有多条信号，按车型、通道和 11/29 位 ID 区分。
4. 以后选择该车型，采集表会显示已知报文含义。**车型信号** 会实时展示原始值、工程值、枚举含义和公式，双击信号可绘图。若日志用 `can0` 等名称，点 **映射通道**，在当前会话把它对应到车型预设里的 `HS-CAN` 等名称。
5. 车型库可离线浏览、添加和编辑报文与信号。**导出车型** 生成保留验证依据和枚举的 JSON，可在另一台电脑导入。**导出 DBC** 每次选择一个 CAN 通道，供外部解码器或仪表开发使用。DBC 文件采用 UTF-8，原始中文名称保存在注释中。若定义了字节范围重叠的信号，外部工具可能需要关闭严格重叠检查。

车型库保存在 `%LOCALAPPDATA%\CANSignalLab\VehiclePresets.json`。AI 解释保留在假设区，写入车型库时由使用者填写验证依据。内置 Mazda 候选公式不会自动进入已验证清单。

## 后续开发优先级

1. 用不同经典蓝牙和 BLE ELM327 记录实车兼容性、有效帧率与拥塞表现，再按型号补充私有 UART 布局。
2. 对齐独立诊断仪 CSV 和 CAN 时间轴，给各候选字段计算相关性、缩放拟合与验证误差。
3. 支持车型信号版本比较和导入合并，显示每次改动的车型、公式、依据和适用条件。

## AI 分析

- **本机 Ollama**。保持服务地址为 `http://localhost:11434/v1`，模型填本机已安装的完整模型名，密钥可留空。
- **远程兼容接口**。填 HTTPS 的 OpenAI 兼容服务地址（例如官方服务的 `https://api.openai.com/v1`）、模型名和密钥。官方域名也可读取 `OPENAI_API_KEY`。程序不会把密钥保存到文件。
- **分析所选 ID**。可用于静态导入或正采集的日志。开启 **实时分析** 后，采集或回放期间每 12 秒检查所选 ID，有新帧时发起分析。一次只运行一个请求。

请求数据包括车型上下文、所选 ID、载荷长度、帧数、周期、变化位、当前解码器参数、最多 16 个载荷样本与相关笔记或标记。远程服务首次使用时会提示确认。AI 给出的字节位置、含义和比例都是候选，验证状态由使用者填写。

## 从源码构建与验证

解压源码，在 Windows PowerShell 或 PowerShell 7 调用 `Build.ps1`。脚本使用 Windows .NET Framework 的 C# 编译器和系统 WinRT 元数据。可用 `CAN-Signal-Lab-2.exe --smoke <目录>` 跑内置验证，结果保存在目录内的 `result.txt`。用例覆盖模拟字节流、车型库持久化、实时解码、DBC、回放和模拟 AI 服务。经典蓝牙、BLE 的实车采集和真实模型服务需在目标环境联调。

## 协议参考

- [ELM327 数据手册](https://www.elmelectronics.com/wp-content/uploads/2017/01/ELM327DS.pdf)
- [LAWICEL CANUSB 支持页](https://www.canusb.com/support/canusb-support/)
- [微软经典蓝牙 Winsock 连接](https://learn.microsoft.com/en-us/windows/win32/bluetooth/bluetooth-and-connect)
- [微软 BLE GATT 客户端](https://learn.microsoft.com/en-us/windows/apps/develop/devices-sensors/gatt-client)
- [OBDLink CX 的 BLE UART 定义](https://support.obdlink.com/support/solutions/articles/43000746707-obdlink-cx-adapter-notes)
- [SavvyCAN 原生日志实现](https://github.com/collin80/SavvyCAN/blob/master/framefileio.cpp)
- [Ollama OpenAI 兼容接口](https://github.com/ollama/ollama/blob/main/docs/api/openai-compatibility.mdx)
- [OpenAI Chat Completions 接口](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)
