using System.ComponentModel;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.Versioning;

namespace Rrr.Companion;

[SupportedOSPlatform("windows")]
internal sealed class ViiperRuntimeManager : IDisposable
{
    private const int DefaultApiPort = 3242;
    private readonly string _bundledDirectory;
    private readonly Action<string>? _statusReporter;
    private readonly Action<string>? _noticeShower;
    private readonly Action? _noticeClearer;
    private readonly object _sync = new();
    private Process? _viiperProcess;
    private bool _disposed;

    public ViiperRuntimeManager(
        string? bundledDirectory = null,
        Action<string>? statusReporter = null,
        Action<string>? noticeShower = null,
        Action? noticeClearer = null)
    {
        _bundledDirectory = bundledDirectory ?? Path.Combine(AppContext.BaseDirectory, "ThirdParty", "VIIPER");
        _statusReporter = statusReporter;
        _noticeShower = noticeShower;
        _noticeClearer = noticeClearer;
    }

    public async Task EnsureStartedAsync(CancellationToken cancellationToken)
    {
        if (_disposed || cancellationToken.IsCancellationRequested)
        {
            return;
        }

        try
        {
            // 1. Si le pilote usbip-win2 est absent et qu'un installateur embarqué existe,
            //    proposer l'installation unique silencieuse avec élévation UAC standard.
            if (!IsUsbipDriverInstalled())
            {
                string? installerPath = FindUsbipInstaller(_bundledDirectory);
                if (installerPath is not null)
                {
                    await InstallUsbipDriverAsync(installerPath, cancellationToken);
                }
                else
                {
                    Report("Pilote de manette virtuelle (usbip-win2) absent et installateur embarqué non trouvé dans ThirdParty\\VIIPER\\.");
                }
            }

            if (_disposed || cancellationToken.IsCancellationRequested)
            {
                return;
            }

            // 2. Ne pas lancer de doublon si VIIPER répond déjà sur 127.0.0.1:3242.
            if (await IsPortOpenAsync(DefaultApiPort, cancellationToken))
            {
                Report("Service de manettes virtuelles (VIIPER) déjà actif.");
                return;
            }

            string? viiperExe = FindViiperExecutable(_bundledDirectory);
            if (viiperExe is null)
            {
                Report("Exécutable viiper.exe non trouvé dans ThirdParty\\VIIPER\\ (les fonctions clavier et souris restent actives).");
                return;
            }

            StartViiperProcess(viiperExe);

            // Attendre brièvement que l'API locale soit prête sans bloquer l'interface.
            for (int i = 0; i < 20 && !cancellationToken.IsCancellationRequested; i++)
            {
                if (await IsPortOpenAsync(DefaultApiPort, cancellationToken))
                {
                    Report("Service de manettes virtuelles prêt.");
                    return;
                }

                await Task.Delay(150, cancellationToken);
            }

            Report("Service de manettes virtuelles démarré en arrière-plan.");
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
        }
        catch (Exception exception)
        {
            Report($"Impossible de préparer le service de manettes : {exception.Message}");
        }
        finally
        {
            _noticeClearer?.Invoke();
        }
    }

    private async Task InstallUsbipDriverAsync(string installerPath, CancellationToken cancellationToken)
    {
        _noticeShower?.Invoke("Préparation unique des manettes : cliquez sur Oui si Windows demande votre accord.");
        Report("Préparation unique des manettes virtuelles (installation du pilote usbip-win2)...");

        bool isMsi = installerPath.EndsWith(".msi", StringComparison.OrdinalIgnoreCase);
        ProcessStartInfo startInfo = isMsi
            ? new ProcessStartInfo
            {
                FileName = "msiexec.exe",
                Arguments = $"/i \"{installerPath}\" /qn /norestart",
                UseShellExecute = true,
                Verb = "runas",
                WindowStyle = ProcessWindowStyle.Hidden,
            }
            : new ProcessStartInfo
            {
                FileName = installerPath,
                Arguments = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP-",
                UseShellExecute = true,
                Verb = "runas",
                WindowStyle = ProcessWindowStyle.Hidden,
            };

        try
        {
            using Process? installer = Process.Start(startInfo);
            if (installer is null)
            {
                Report("L'installation du pilote des manettes n'a pas pu démarrer.");
                return;
            }

            await installer.WaitForExitAsync(cancellationToken);
            if (installer.ExitCode == 0)
            {
                Report("Pilote des manettes virtuelles installé avec succès.");
            }
            else
            {
                Report($"Installation du pilote des manettes terminée avec le code {installer.ExitCode}.");
            }
        }
        catch (Win32Exception exception) when (exception.NativeErrorCode == 1223)
        {
            // L'utilisateur a cliqué sur Non dans la fenêtre UAC Windows.
            Report("Installation des manettes annulée. Le clavier et la souris fonctionnent normalement.");
        }
        catch (Exception exception)
        {
            Report($"Erreur lors de l'installation du pilote des manettes : {exception.Message}");
        }
        finally
        {
            _noticeClearer?.Invoke();
        }
    }

    private void StartViiperProcess(string exePath)
    {
        lock (_sync)
        {
            if (_disposed)
            {
                return;
            }

            ProcessStartInfo startInfo = new()
            {
                FileName = exePath,
                Arguments = "server --no-tray --api.addr=127.0.0.1:3242 --usb.addr=127.0.0.1:3241",
                WorkingDirectory = Path.GetDirectoryName(exePath) ?? AppContext.BaseDirectory,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = false,
                RedirectStandardError = false,
            };

            // Assure que usbip.exe est visible immédiatement après l'installation
            // sans obliger l'utilisateur à redémarrer Windows.
            string usbipDir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
                "USBip");
            if (Directory.Exists(usbipDir))
            {
                string currentPath = startInfo.Environment.TryGetValue("PATH", out string? p) && p is not null
                    ? p
                    : Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
                if (!currentPath.Contains(usbipDir, StringComparison.OrdinalIgnoreCase))
                {
                    startInfo.Environment["PATH"] = $"{usbipDir};{currentPath}";
                }
            }

            _viiperProcess = Process.Start(startInfo);
            if (_viiperProcess is not null)
            {
                Report("Service de manettes virtuelles démarré automatiquement.");
            }
        }
    }

    public void Dispose()
    {
        Process? processToStop;
        lock (_sync)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;
            processToStop = _viiperProcess;
            _viiperProcess = null;
        }

        if (processToStop is null)
        {
            return;
        }

        try
        {
            if (!processToStop.HasExited)
            {
                processToStop.Kill(entireProcessTree: true);
                processToStop.WaitForExit(2_000);
            }
        }
        catch
        {
        }
        finally
        {
            processToStop.Dispose();
        }
    }

    internal static bool IsUsbipDriverInstalled()
    {
        if (QueryServiceExists("usbip2_ude") || QueryServiceExists("usbip2_filter"))
        {
            return true;
        }

        string programFilesDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
            "USBip");
        return Directory.Exists(programFilesDir);
    }

    private static bool QueryServiceExists(string serviceName)
    {
        try
        {
            using Process? process = Process.Start(new ProcessStartInfo
            {
                FileName = "sc.exe",
                Arguments = $"query {serviceName}",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            });
            if (process is null)
            {
                return false;
            }

            if (!process.WaitForExit(2_000))
            {
                try { process.Kill(); } catch { }
                return false;
            }

            return process.ExitCode == 0;
        }
        catch
        {
            return false;
        }
    }

    internal static string? FindViiperExecutable(string bundledDirectory)
    {
        string bundled = Path.Combine(bundledDirectory, "viiper.exe");
        if (File.Exists(bundled))
        {
            return bundled;
        }

        string localAppData = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "VIIPER",
            "viiper.exe");
        return File.Exists(localAppData) ? localAppData : null;
    }

    internal static string? FindUsbipInstaller(string bundledDirectory)
    {
        if (!Directory.Exists(bundledDirectory))
        {
            return null;
        }

        return Directory.EnumerateFiles(bundledDirectory)
            .Where(path =>
            {
                string name = Path.GetFileName(path);
                bool isInstallerExt = name.EndsWith(".msi", StringComparison.OrdinalIgnoreCase) ||
                                      name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase);
                return isInstallerExt && name.Contains("usbip", StringComparison.OrdinalIgnoreCase);
            })
            .OrderBy(path => path, StringComparer.OrdinalIgnoreCase)
            .FirstOrDefault();
    }

    private static async Task<bool> IsPortOpenAsync(int port, CancellationToken cancellationToken)
    {
        using TcpClient client = new();
        using CancellationTokenSource timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(250);
        try
        {
            await client.ConnectAsync(IPAddress.Loopback, port, timeout.Token);
            return true;
        }
        catch
        {
            return false;
        }
    }

    private void Report(string message)
    {
        Console.WriteLine(message);
        _statusReporter?.Invoke(message);
    }
}
