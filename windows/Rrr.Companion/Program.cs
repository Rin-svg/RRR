using System.Runtime.Versioning;

using Windows.Devices.Bluetooth;

namespace Rrr.Companion;

[SupportedOSPlatform("windows10.0.17763")]
internal static class Program
{
    private static async Task<int> Main()
    {
        if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 17763))
        {
            Console.Error.WriteLine("Le compagnon RRR nécessite Windows 10 version 1809 ou ultérieure.");
            return 1;
        }

        using CancellationTokenSource cancellation = new();
        ConsoleCancelEventHandler cancelHandler = (_, eventArgs) =>
        {
            eventArgs.Cancel = true;
            cancellation.Cancel();
        };
        Console.CancelKeyPress += cancelHandler;

        try
        {
            BluetoothAdapter? adapter = await BluetoothAdapter.GetDefaultAsync();
            ulong? bluetoothAddress = adapter?.BluetoothAddress is > 0
                ? adapter.BluetoothAddress
                : null;
            await using UdpCompanionServer udpServer = new(
                companionId: Security.CompanionIdentity.LoadOrCreate(),
                bluetoothAddress: bluetoothAddress);
            await using RfcommCompanionServer rfcommServer = new(udpServer);
            await Task.WhenAll(
                udpServer.RunAsync(cancellation.Token),
                rfcommServer.RunAsync(cancellation.Token));
            return 0;
        }
        catch (OperationCanceledException) when (cancellation.IsCancellationRequested)
        {
            return 0;
        }
        finally
        {
            Console.CancelKeyPress -= cancelHandler;
        }
    }
}
