using System.Net.Sockets;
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
        using ViiperRuntimeManager viiperRuntime = new(
            statusReporter: window.ReportStatus,
            noticeShower: window.ShowNotice,
            noticeClearer: window.ClearNotice);

        Task runTask = Task.Run(async () =>
        {
            BluetoothAdapter? adapter = null;
            try
            {
                adapter = await BluetoothAdapter.GetDefaultAsync();
            }
            catch (Exception exception)
            {
                window.ReportStatus($"Adaptateur Bluetooth indisponible : {exception.Message}");
            }

            ulong? bluetoothAddress = adapter?.BluetoothAddress is > 0
                ? adapter.BluetoothAddress
                : null;

            using MicAudioReceiver micReceiver = new(statusReporter: window.ReportStatus);
            await using UdpCompanionServer udpServer = new(
                companionId: Security.CompanionIdentity.LoadOrCreate(),
                bluetoothAddress: bluetoothAddress,
                pairingCodes: pairingCodes,
                statusReporter: window.ReportStatus);

            udpServer.DeviceOpened += window.SetDeviceConnected;
            udpServer.DeviceConnected += window.SetDeviceConnected;
            udpServer.DeviceDisconnected += window.SetDeviceDisconnected;
            udpServer.PairingRequested += window.NotifyPairingRequested;
            window.ConfigureActions(
                udpServer.DisconnectActiveSessionsAsync,
                udpServer.ForgetDeviceAsync);
            window.ConfigureDiagnostics(
                udpServer.GetGamepadDiagnostics,
                micReceiver.GetStatus);

            bool bluetoothReady = false;
            RfcommCompanionServer? rfcommServer = null;
            List<Task> servers =
            [
                udpServer.RunAsync(cancellation.Token),
                micReceiver.RunAsync(cancellation.Token),
            ];

            if (bluetoothAddress is not null)
            {
                try
                {
                    rfcommServer = new RfcommCompanionServer(udpServer, window.ReportStatus);
                    bluetoothReady = true;
                    servers.Add(RunRfcommSafelyAsync(rfcommServer, window, cancellation.Token));
                }
                catch (Exception exception)
                {
                    window.ReportStatus($"Serveur Bluetooth RFCOMM indisponible : {exception.Message}");
                }
            }
            else
            {
                window.ReportStatus("Bluetooth indisponible sur ce PC (Wi-Fi et USB restent actifs).");
            }

            window.UpdateTransportAvailability(NetworkEnvironment.DetectTransports(bluetoothReady));

            _ = Task.Run(() =>
            {
                FirewallCheckResult firewall = NetworkEnvironment.CheckUdpFirewall(udpServer.LocalPort);
                window.UpdateFirewallStatus(firewall);
            }, cancellation.Token);

            _ = Task.Run(() => viiperRuntime.EnsureStartedAsync(cancellation.Token), cancellation.Token);

            try
            {
                await Task.WhenAll(servers);
            }
            finally
            {
                if (rfcommServer is not null)
                {
                    await rfcommServer.DisposeAsync();
                }
            }
        });

        _ = runTask.ContinueWith(
            completed =>
            {
                if (!completed.IsFaulted || window.IsDisposed)
                {
                    return;
                }

                Exception error = completed.Exception!.GetBaseException();
                string details = DescribeStartupError(error);
                try
                {
                    window.BeginInvoke(new Action(() =>
                    {
                        MessageBox.Show(
                            window,
                            $"Le compagnon RRR s'est arrêté.\n{details}",
                            "RRR Compagnon",
                            MessageBoxButtons.OK,
                            MessageBoxIcon.Error);
                        window.ForceClose();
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

    private static async Task RunRfcommSafelyAsync(
        RfcommCompanionServer rfcommServer,
        CompanionWindow window,
        CancellationToken cancellationToken)
    {
        try
        {
            await rfcommServer.RunAsync(cancellationToken);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
        }
        catch (Exception exception)
        {
            window.ReportStatus($"Bluetooth RFCOMM arrêté ({exception.Message}) — Wi-Fi et USB restent actifs.");
            window.UpdateTransportAvailability(NetworkEnvironment.DetectTransports(bluetoothServerReady: false));
        }
    }

    private static string DescribeStartupError(Exception error) => error switch
    {
        SocketException { SocketErrorCode: SocketError.AddressAlreadyInUse } =>
            $"Le port UDP {NetworkEnvironment.UdpPort} est déjà utilisé par une autre application.\n" +
            "Fermez l'autre programme puis relancez le compagnon RRR.",
        SocketException { SocketErrorCode: SocketError.AccessDenied } or UnauthorizedAccessException =>
            "Accès refusé aux sockets ou au Bluetooth.\n" +
            "Vérifiez les autorisations du pare-feu Windows ou relancez en tant qu'administrateur.",
        _ => error.Message,
    };
}
