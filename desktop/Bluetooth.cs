using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Foundation;
using Windows.Storage.Streams;

namespace CanSignalLab
{
    sealed class BluetoothChoice
    {
        public string Name;
        public ulong Address;
        public BluetoothAddressType AddressType;
        public bool Ble, Paired;
        public override string ToString() { return Name + "  ·  " + Address.ToString("X12") + (Paired ? "  ·  已配对" : ""); }
    }

    static class Bluetooth
    {
        public static BluetoothChoice[] Find(bool ble)
        {
            if (!ble) return RfcommLink.FindPaired();
            BluetoothAdapter adapter;
            try { adapter = Get(BluetoothAdapter.GetDefaultAsync(), CancellationToken.None, 5000); }
            catch (Exception ex)
            {
                if (ex.HResult != unchecked((int)0x800710DF) && !(ex is FileNotFoundException)) throw;
                throw new IOException("Windows 蓝牙服务或 BLE 硬件未就绪。请检查蓝牙开关和驱动。", ex);
            }
            if (adapter == null || !adapter.IsLowEnergySupported)
                throw new IOException("Windows 未发现支持 BLE 的蓝牙硬件。");
            var watcher = new BluetoothLEAdvertisementWatcher { ScanningMode = BluetoothLEScanningMode.Active };
            var result = new ConcurrentDictionary<ulong, BluetoothChoice>();
            TypedEventHandler<BluetoothLEAdvertisementWatcher, BluetoothLEAdvertisementReceivedEventArgs> receive = (sender, args) =>
            {
                string name = args.Advertisement.LocalName;
                if (string.IsNullOrWhiteSpace(name) && !args.Advertisement.ServiceUuids.Any(BleLink.IsKnownService)) return;
                var choice = new BluetoothChoice { Address = args.BluetoothAddress, AddressType = args.BluetoothAddressType,
                    Name = string.IsNullOrWhiteSpace(name) ? "BLE UART" : name, Ble = true };
                result.AddOrUpdate(choice.Address, choice, (key, previous) => string.IsNullOrWhiteSpace(name) ? previous : choice);
            };
            watcher.Received += receive;
            try
            {
                watcher.Start();
                var watch = Stopwatch.StartNew();
                while (watch.ElapsedMilliseconds < 5000 && watcher.Status == BluetoothLEAdvertisementWatcherStatus.Started)
                    Thread.Sleep(80);
                if (watcher.Status == BluetoothLEAdvertisementWatcherStatus.Aborted)
                    throw new IOException("BLE 扫描已中止。请检查 Windows 蓝牙开关。");
            }
            finally { watcher.Stop(); watcher.Received -= receive; }
            return result.Values.OrderBy(x => x.Name).ToArray();
        }

        internal static bool Ready(IAsyncInfo operation, CancellationToken token, int timeout)
        {
            var clock = Stopwatch.StartNew();
            while (operation.Status == AsyncStatus.Started)
            {
                token.ThrowIfCancellationRequested();
                if (clock.ElapsedMilliseconds >= timeout) return false;
                token.WaitHandle.WaitOne(10);
            }
            return true;
        }

        internal static T Get<T>(IAsyncOperation<T> operation, CancellationToken token, int timeout)
        {
            try
            {
                if (!Ready(operation, token, timeout)) throw new TimeoutException("蓝牙操作等待超时。");
                return operation.GetResults();
            }
            finally { Release(operation); }
        }

        internal static void Release(IAsyncInfo operation)
        {
            if (operation == null) return;
            try
            {
                if (operation.Status == AsyncStatus.Started) operation.Cancel();
                operation.Close();
            }
            catch (System.Runtime.InteropServices.COMException) { }
            catch (InvalidOperationException) { }
        }
    }

    sealed class RfcommLink : AdapterLink
    {
        static readonly AddressFamily BluetoothFamily = (AddressFamily)32;
        static readonly Guid SerialPortProfile = new Guid("00001101-0000-1000-8000-00805f9b34fb");
        Socket socket;

        public RfcommLink(BluetoothChoice device, CancellationToken token)
        {
            try
            {
                socket = new Socket(BluetoothFamily, SocketType.Stream, (ProtocolType)3);
                var connection = socket.BeginConnect(new SppEndpoint(device.Address), null, null);
                int ready = WaitHandle.WaitAny(new[] { connection.AsyncWaitHandle, token.WaitHandle }, 12000);
                token.ThrowIfCancellationRequested();
                if (ready == WaitHandle.WaitTimeout) throw new TimeoutException("经典蓝牙连接超时。请检查适配器是否已经被其他应用占用。");
                socket.EndConnect(connection);
            }
            catch { Dispose(); throw; }
        }

        public int Read(byte[] buffer, int count)
        {
            if (!socket.Poll(200000, SelectMode.SelectRead)) throw new TimeoutException();
            return socket.Receive(buffer, 0, count, SocketFlags.None);
        }

        public void Write(string command)
        {
            byte[] bytes = Encoding.ASCII.GetBytes(command);
            for (int sent = 0; sent < bytes.Length;)
            {
                if (!socket.Poll(1000000, SelectMode.SelectWrite)) throw new TimeoutException("蓝牙发送超时。");
                int written = socket.Send(bytes, sent, bytes.Length - sent, SocketFlags.None);
                if (written <= 0) throw new IOException("经典蓝牙已断开。");
                sent += written;
            }
        }

        public void DiscardInput() { }
        public void Dispose() { if (socket != null) socket.Dispose(); }

        internal sealed class SppEndpoint : EndPoint
        {
            readonly ulong address;
            public SppEndpoint(ulong address) { this.address = address; }
            public override AddressFamily AddressFamily { get { return BluetoothFamily; } }
            public override SocketAddress Serialize()
            {
                // SOCKADDR_BTH is packed. Port zero tells Winsock to resolve the SPP service.
                var value = new SocketAddress(AddressFamily, 30);
                byte[] mac = BitConverter.GetBytes(address);
                byte[] service = SerialPortProfile.ToByteArray();
                for (int i = 0; i < 8; i++) value[i + 2] = mac[i];
                for (int i = 0; i < 16; i++) value[i + 10] = service[i];
                return value;
            }
            public override EndPoint Create(SocketAddress value)
            {
                ulong mac = 0;
                for (int i = 0; i < 8; i++) mac |= (ulong)value[i + 2] << (i * 8);
                return new SppEndpoint(mac);
            }
        }

        [StructLayout(LayoutKind.Sequential)]
        struct SearchParameters
        {
            public int Size, Authenticated, Remembered, Unknown, Connected, IssueInquiry;
            public byte TimeoutMultiplier;
            public IntPtr Radio;
        }
        [StructLayout(LayoutKind.Sequential)]
        struct SystemTime
        {
            public ushort Year, Month, Weekday, Day, Hour, Minute, Second, Milliseconds;
        }
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct DeviceInfo
        {
            public int Size;
            public ulong Address;
            public uint Class;
            public int Connected, Remembered, Authenticated;
            public SystemTime LastSeen, LastUsed;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 248)] public string Name;
        }
        [DllImport("bthprops.cpl", SetLastError = true, ExactSpelling = true)]
        static extern IntPtr BluetoothFindFirstDevice(ref SearchParameters parameters, ref DeviceInfo info);
        [DllImport("bthprops.cpl", SetLastError = true, ExactSpelling = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool BluetoothFindNextDevice(IntPtr search, ref DeviceInfo info);
        [DllImport("bthprops.cpl", ExactSpelling = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        static extern bool BluetoothFindDeviceClose(IntPtr search);

        internal static BluetoothChoice[] FindPaired()
        {
            var settings = new SearchParameters { Size = Marshal.SizeOf(typeof(SearchParameters)), Authenticated = 1 };
            var item = new DeviceInfo { Size = Marshal.SizeOf(typeof(DeviceInfo)) };
            var entries = new Dictionary<ulong, BluetoothChoice>();
            IntPtr handle = BluetoothFindFirstDevice(ref settings, ref item);
            if (handle == IntPtr.Zero)
            {
                int error = Marshal.GetLastWin32Error();
                if (error == 0 || error == 2 || error == 6 || error == 259 || error == 1168) return new BluetoothChoice[0];
                throw new System.ComponentModel.Win32Exception(error);
            }
            try
            {
                do
                {
                    if (item.Authenticated != 0 && item.Address != 0)
                        entries[item.Address] = new BluetoothChoice { Address = item.Address, Paired = true,
                            Name = string.IsNullOrWhiteSpace(item.Name) ? "蓝牙设备" : item.Name };
                }
                while (BluetoothFindNextDevice(handle, ref item));
            }
            finally { BluetoothFindDeviceClose(handle); }
            return entries.Values.OrderBy(x => x.Name).ToArray();
        }
    }

    sealed class BleLink : AdapterLink
    {
        static readonly Guid[][] Uarts = {
            new[] { Short("fff0"), Short("fff2"), Short("fff1") },
            new[] { Short("ffe0"), Short("ffe1"), Short("ffe1") },
            new[] { Nus(1), Nus(2), Nus(3) }
        };
        readonly BlockingCollection<byte[]> packets = new BlockingCollection<byte[]>(2048);
        readonly CancellationToken token;
        BluetoothLEDevice device;
        IReadOnlyList<GattDeviceService> services;
        GattCharacteristic tx, rx;
        bool subscribed;
        byte[] current;
        int position, notificationError, closing;

        static Guid Short(string id) { return new Guid("0000" + id + "-0000-1000-8000-00805f9b34fb"); }
        static Guid Nus(int id) { return new Guid("6e40000" + id + "-b5a3-f393-e0a9-e50e24dcca9e"); }
        internal static bool IsKnownService(Guid uuid) { return Uarts.Any(uart => uart[0] == uuid); }

        public BleLink(BluetoothChoice choice, CancellationToken token)
        {
            this.token = token;
            try
            {
                var open = choice.AddressType == BluetoothAddressType.Public || choice.AddressType == BluetoothAddressType.Random
                    ? BluetoothLEDevice.FromBluetoothAddressAsync(choice.Address, choice.AddressType)
                    : BluetoothLEDevice.FromBluetoothAddressAsync(choice.Address);
                device = Bluetooth.Get(open, token, 10000);
                if (device == null) throw new IOException("Windows 无法打开此 BLE 设备。");
                var discovered = Bluetooth.Get(device.GetGattServicesAsync(BluetoothCacheMode.Uncached), token, 12000);
                if (discovered.Status != GattCommunicationStatus.Success)
                    throw new IOException("BLE 服务不可用 · " + discovered.Status + "。请检查供电、配对和其他连接。");
                services = discovered.Services;
                foreach (var uart in Uarts)
                {
                    var service = services.FirstOrDefault(item => item.Uuid == uart[0]);
                    if (service == null) continue;
                    var result = Bluetooth.Get(service.GetCharacteristicsAsync(BluetoothCacheMode.Uncached), token, 7000);
                    if (result.Status != GattCommunicationStatus.Success)
                        throw new IOException("BLE UART 特征读取失败 · " + result.Status + "。");
                    tx = result.Characteristics.FirstOrDefault(x => x.Uuid == uart[1] && CanWrite(x));
                    rx = result.Characteristics.FirstOrDefault(x => x.Uuid == uart[2] && CanNotify(x));
                    if (tx != null && rx != null) break;
                }
                if (tx == null || rx == null) throw new IOException("未找到兼容的 BLE UART 服务（FFF0、FFE0 或 Nordic UART）。");
                rx.ValueChanged += OnData;
                subscribed = true;
                var mode = rx.CharacteristicProperties.HasFlag(GattCharacteristicProperties.Notify)
                    ? GattClientCharacteristicConfigurationDescriptorValue.Notify : GattClientCharacteristicConfigurationDescriptorValue.Indicate;
                var status = Bluetooth.Get(rx.WriteClientCharacteristicConfigurationDescriptorAsync(mode), token, 10000);
                if (status != GattCommunicationStatus.Success)
                    throw new IOException("无法订阅 BLE 数据 · " + status + "。如 Windows 弹出配对请求，请在设备端确认。");
            }
            catch { Dispose(); throw; }
        }

        static bool CanWrite(GattCharacteristic value)
        {
            return (value.CharacteristicProperties & (GattCharacteristicProperties.Write | GattCharacteristicProperties.WriteWithoutResponse)) != 0;
        }

        static bool CanNotify(GattCharacteristic value)
        {
            return (value.CharacteristicProperties & (GattCharacteristicProperties.Notify | GattCharacteristicProperties.Indicate)) != 0;
        }

        void OnData(GattCharacteristic sender, GattValueChangedEventArgs args)
        {
            if (Volatile.Read(ref closing) != 0) return;
            try
            {
                using (var reader = DataReader.FromBuffer(args.CharacteristicValue))
                {
                    var bytes = new byte[reader.UnconsumedBufferLength];
                    reader.ReadBytes(bytes);
                    if (bytes.Length > 0 && !packets.TryAdd(bytes)) Interlocked.Exchange(ref notificationError, 1);
                }
            }
            catch { if (Volatile.Read(ref closing) == 0) Interlocked.Exchange(ref notificationError, 1); }
        }

        public int Read(byte[] buffer, int count)
        {
            if (Volatile.Read(ref notificationError) != 0) throw new IOException("BLE 数据接收中断或缓冲区已满。");
            if (current == null || position == current.Length)
            {
                if (!packets.TryTake(out current, 200, token))
                {
                    if (device.ConnectionStatus == BluetoothConnectionStatus.Disconnected)
                        throw new IOException("BLE 适配器已断开。");
                    throw new TimeoutException();
                }
                position = 0;
            }
            int copied = Math.Min(count, current.Length - position);
            Array.Copy(current, position, buffer, 0, copied);
            position += copied;
            return copied;
        }

        public void Write(string command)
        {
            using (var writer = new DataWriter())
            {
                writer.WriteString(command);
                var option = tx.CharacteristicProperties.HasFlag(GattCharacteristicProperties.Write)
                    ? GattWriteOption.WriteWithResponse : GattWriteOption.WriteWithoutResponse;
                var status = Bluetooth.Get(tx.WriteValueAsync(writer.DetachBuffer(), option), token, 1800);
                if (status != GattCommunicationStatus.Success) throw new IOException("BLE 适配器未接收命令 · " + status + "。");
            }
        }

        public void DiscardInput()
        {
            current = null;
            position = 0;
            byte[] ignored;
            while (packets.TryTake(out ignored)) { }
        }

        public void Dispose()
        {
            Interlocked.Exchange(ref closing, 1);
            if (subscribed) rx.ValueChanged -= OnData;
            if (services != null)
                foreach (var service in services) service.Dispose();
            if (device != null) device.Dispose();
            packets.Dispose();
        }
    }
}
