using System.Runtime.Versioning;
using System.Windows.Forms;

using Windows.Devices.Bluetooth;

namespace Rrr.Companion;

[SupportedOSPlatform("windows10.0.17763")]
internal static class Program
{
    [STAThread]
    private static int Main()
    {
        if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 17763))
        {
            Console.Error.WriteLine("Le compagnon RRR nécessite Windows 10 version 1809 ou ultérieure.");
            return 1;
        }

        ApplicationConfiguration.Initialize();

        using CancellationTokenSource cancellation = new();
        PairingCodeManager pairingCodes = new();
        using CompanionWindow window = new(pairingCodes, cancellation.Cancel);
        Task runTask = Task.Run(async () =>
        {
            BluetoothAdapter? adapter = await BluetoothAdapter.GetDefaultAsync();
            ulong? bluetoothAddress = adapter?.BluetoothAddress is > 0
                ? adapter.BluetoothAddress
                : null;
            await using UdpCompanionServer udpServer = new(
                companionId: Security.CompanionIdentity.LoadOrCreate(),
                bluetoothAddress: bluetoothAddress,
                pairingCodes: pairingCodes);
            await using RfcommCompanionServer rfcommServer = new(udpServer);
            await Task.WhenAll(
                udpServer.RunAsync(cancellation.Token),
                rfcommServer.RunAsync(cancellation.Token));
        });

        _ = runTask.ContinueWith(
            completed =>
            {
                if (!completed.IsFaulted || window.IsDisposed)
                {
                    return;
                }

                Exception error = completed.Exception!.GetBaseException();
                try
                {
                    window.BeginInvoke(new Action(() =>
                    {
                        MessageBox.Show(
                            window,
                            $"Le compagnon RRR s'est arrêté.\n{error.Message}",
                            "RRR Compagnon",
                            MessageBoxButtons.OK,
                            MessageBoxIcon.Error);
                        window.Close();
                    }));
                }
                catch (Exception exception) when (exception is InvalidOperationException or ObjectDisposedException)
                {
                }
            },
            CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);

        Application.Run(window);
        cancellation.Cancel();

        try
        {
            runTask.GetAwaiter().GetResult();
        }
        catch (OperationCanceledException)
        {
        }

        return 0;
    }
}
