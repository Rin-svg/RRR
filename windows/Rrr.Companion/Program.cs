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
            using VbcableRuntimeManager vbcableRuntime = new(
                statusReporter: window.ReportStatus,
                noticeShower: window.ShowNotice,
                noticeClearer: window.ClearNotice,
                micRefreshRequested: () => micReceiver.RefreshOutputDevice());
            using GameAudioLoopbackSender gameAudioSender = new(statusReporter: window.ReportStatus);
            await using UdpCompanionServer udpServer = new(
                companionId: Security.CompanionIdentity.LoadOrCreate(),
                bluetoothAddress: bluetoothAddress,
                pairingCodes: pairingCodes,
                statusReporter: window.ReportStatus);

            udpServer.DeviceOpened += window.SetDeviceConnected;
            udpServer.DeviceConnected += window.SetDeviceConnected;
            udpServer.DeviceDisconnected += window.SetDeviceDisconnected;
            udpServer.PairingRequested += window.NotifyPairingRequested;
            udpServer.AudioSessionActivated += gameAudioSender.AuthorizeSession;
            udpServer.AudioSessionCleared += gameAudioSender.RevokeSession;
            udpServer.MicSessionActivated += micReceiver.AuthorizeSession;
            udpServer.MicSessionCleared += micReceiver.RevokeSession;
            window.ConfigureActions(
                udpServer.DisconnectActiveSessionsAsync,
                udpServer.ForgetDeviceAsync);
            window.ConfigureDiagnostics(
                udpServer.GetGamepadDiagnostics,
                micReceiver.GetStatus,
                gameAudioSender.GetStatus,
                enabled => udpServer.GuideGameBarShortcutEnabled = enabled,
                udpServer.GuideGameBarShortcutEnabled);

            RfcommCompanionServer? rfcommServer = null;
            List<Task> servers =
            [
                udpServer.RunAsync(cancellation.Token),
                micReceiver.RunAsync(cancellation.Token),
                gameAudioSender.RunAsync(cancellation.Token),
            ];

            if (bluetoothAddress is not null)
            {
                servers.Add(RunRfcommSafelyAsync(
                    () =>
                    {
                        RfcommCompanionServer server = new(
                            udpServer,
                            window.ReportStatus,
                            listeningStarted: () =>
                            {
                                window.UpdateRfcommStatus(
                                    "écoute active — le serveur démarre automatiquement avec le compagnon");
                                window.UpdateTransportAvailability(
                                    NetworkEnvironment.DetectTransports(bluetoothServerReady: true));
                            });
                        rfcommServer = server;
                        return server;
                    },
                    () => rfcommServer = null,
                    window,
                    cancellation.Token));
            }
            else
            {
                window.UpdateRfcommStatus("indisponible — adaptateur Bluetooth absent sur ce PC");
                window.ReportStatus("Bluetooth indisponible sur ce PC (Wi-Fi et USB restent actifs).");
            }

            window.UpdateTransportAvailability(
                NetworkEnvironment.DetectTransports(rfcommServer?.IsListening == true));

            // Les interfaces réseau changent pendant la vie du compagnon (partage USB activé
            // ou coupé, Wi-Fi). On rafraîchit les pastilles pour que l'USB apparaisse « Prêt »
            // dès que le partage de connexion USB est actif, sans redémarrer le compagnon.
            _ = Task.Run(async () =>
            {
                while (!cancellation.IsCancellationRequested)
                {
                    try
                    {
                        await Task.Delay(2000, cancellation.Token);
                    }
                    catch (OperationCanceledException)
                    {
                        break;
                    }

                    window.UpdateTransportAvailability(
                        NetworkEnvironment.DetectTransports(rfcommServer?.IsListening == true));
                }
            }, cancellation.Token);

            _ = Task.Run(() =>
            {
                FirewallCheckResult firewall = NetworkEnvironment.CheckUdpFirewall(udpServer.LocalPort);
                window.UpdateFirewallStatus(firewall);
            }, cancellation.Token);

            // §10.5 : détecter toutes les secondes une fenêtre administrateur active pendant
            // une session clavier ou souris, sans jamais s'élever automatiquement.
            bool companionElevated = Input.ElevationGuard.IsCurrentProcessElevated();
            _ = Task.Run(async () =>
            {
                while (!cancellation.IsCancellationRequested)
                {
                    try
                    {
                        await Task.Delay(Input.ElevationGuard.CheckIntervalMs, cancellation.Token);
                    }
                    catch (OperationCanceledException)
                    {
                        break;
                    }

                    bool isKbMouse = udpServer.HasActiveKeyboardOrMouseSession;
                    bool foregroundElevated = isKbMouse && Input.ElevationGuard.IsForegroundWindowElevated();
                    bool warn = Input.ElevationGuard.ShouldShowElevationBanner(
                        isKbMouse,
                        companionElevated,
                        foregroundElevated);
                    window.SetElevationWarning(warn);
                }
            }, cancellation.Token);

            // Séquence unique : préparer VB-CABLE d'abord, puis VIIPER, pour ne pas mélanger les bandeaux.
            _ = Task.Run(async () =>
            {
                await vbcableRuntime.EnsureInstalledAsync(cancellation.Token);
                await viiperRuntime.EnsureStartedAsync(cancellation.Token);
            }, cancellation.Token);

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

    private const int RfcommRetryDelaySeconds = 5;

    private static async Task RunRfcommSafelyAsync(
        Func<RfcommCompanionServer> createServer,
        Action clearServer,
        CompanionWindow window,
        CancellationToken cancellationToken)
    {
        // Le service RFCOMM Windows échoue tant que la radio Bluetooth n'est pas prête
        // (0x800710DF « périphérique pas prêt »), par exemple si le compagnon démarre avant
        // l'activation du Bluetooth. On réessaie donc régulièrement au lieu d'abandonner.
        while (!cancellationToken.IsCancellationRequested)
        {
            RfcommCompanionServer rfcommServer = createServer();
            try
            {
                await rfcommServer.RunAsync(cancellationToken);
                return;
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception exception)
            {
                window.UpdateRfcommStatus(
                    $"arrêté — {exception.Message} (nouvel essai dans {RfcommRetryDelaySeconds} s)");
                window.ReportStatus(
                    $"Bluetooth RFCOMM arrêté ({exception.Message}) — nouvel essai dans " +
                    $"{RfcommRetryDelaySeconds} s.");
                window.UpdateTransportAvailability(
                    NetworkEnvironment.DetectTransports(bluetoothServerReady: false));
            }
            finally
            {
                clearServer();
                try
                {
                    await rfcommServer.DisposeAsync();
                }
                catch (Exception)
                {
                }
            }

            try
            {
                await Task.Delay(TimeSpan.FromSeconds(RfcommRetryDelaySeconds), cancellationToken);
            }
            catch (OperationCanceledException)
            {
                return;
            }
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
