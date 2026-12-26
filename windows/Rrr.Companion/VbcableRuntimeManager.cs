using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.Versioning;
using Microsoft.Win32;

namespace Rrr.Companion;

internal enum VbcableStartupAction
{
    AlreadyInstalled,
    MissingInstaller,
    Install,
}

/// <summary>
/// Prépare le micro téléphone au premier démarrage : si « CABLE Input » (VB-CABLE)
/// est absent et que l'installateur embarqué existe, l'installe silencieusement
/// avec l'élévation UAC standard, puis rafraîchit la détection du micro.
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class VbcableRuntimeManager : IDisposable
{
    public const string InstallerFileName = "VBCABLE_Setup_x64.exe";
    public const string InstallerArguments = "-i -h";

    public const string PreparingNotice =
        "Préparation unique du micro téléphone : cliquez sur Oui si Windows demande votre accord.";

    public const string RestartRequiredMessage =
        "Redémarrez votre PC pour finaliser le pilote audio VB-CABLE, puis relancez RRR Compagnon.";

    public const string DeclinedMessage =
        "Installation du micro annulée. Le clavier, la souris et les manettes fonctionnent normalement.";

    private const int ErrorCancelled = 1223;
    private const int InstallSuccessRebootRequired = 3010;

    private readonly string _bundledDirectory;
    private readonly Action<string>? _statusReporter;
    private readonly Action<string>? _noticeShower;
    private readonly Action? _noticeClearer;
    private readonly Func<bool> _virtualCableDetector;
    private readonly Func<string, Task<int>> _installerRunner;
    private readonly Action? _micRefreshRequested;
    private readonly Func<bool> _restartRequiredDetector;
    private readonly TimeSpan _detectionPollInterval;
    private readonly int _detectionPollAttempts;
    private bool _disposed;

    public VbcableRuntimeManager(
        string? bundledDirectory = null,
        Action<string>? statusReporter = null,
        Action<string>? noticeShower = null,
        Action? noticeClearer = null,
        Func<bool>? virtualCableDetector = null,
        Func<string, Task<int>>? installerRunner = null,
        Action? micRefreshRequested = null,
        Func<bool>? restartRequiredDetector = null,
        TimeSpan? detectionPollInterval = null,
        int detectionPollAttempts = 20)
    {
        _bundledDirectory = bundledDirectory ?? GetDefaultBundledDirectory();
        _statusReporter = statusReporter;
        _noticeShower = noticeShower;
        _noticeClearer = noticeClearer;
        _virtualCableDetector = virtualCableDetector ?? MicAudioReceiver.IsVirtualCablePresent;
        _installerRunner = installerRunner ?? RunInstallerAsync;
        _micRefreshRequested = micRefreshRequested;
        _restartRequiredDetector = restartRequiredDetector ?? IsRestartRequired;
        _detectionPollInterval = detectionPollInterval ?? TimeSpan.FromMilliseconds(500);
        _detectionPollAttempts = Math.Max(1, detectionPollAttempts);
    }

    public async Task EnsureInstalledAsync(CancellationToken cancellationToken)
    {
        if (_disposed || cancellationToken.IsCancellationRequested)
        {
            return;
        }

        try
        {
            bool virtualCablePresent = _virtualCableDetector();
            string? installerPath = FindInstaller(_bundledDirectory);
            switch (Decide(virtualCablePresent, installerPath is not null))
            {
                case VbcableStartupAction.AlreadyInstalled:
                    Report("Micro téléphone : VB-CABLE déjà présent, aucune installation nécessaire.");
                    break;

                case VbcableStartupAction.MissingInstaller:
                    Report("Micro téléphone : VB-CABLE absent et installateur embarqué non trouvé dans ThirdParty\\VBCABLE\\.");
                    break;

                case VbcableStartupAction.Install:
                    await InstallAsync(installerPath!, cancellationToken);
                    break;
            }
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
        }
        catch (Exception exception)
        {
            Report($"Impossible de préparer le micro téléphone : {exception.Message}");
        }
    }

    private async Task InstallAsync(string installerPath, CancellationToken cancellationToken)
    {
        _noticeShower?.Invoke(PreparingNotice);
        Report("Préparation unique du micro téléphone (installation de VB-CABLE)...");
        bool keepNotice = false;

        try
        {
            int exitCode;
            try
            {
                exitCode = await _installerRunner(installerPath).WaitAsync(cancellationToken);
            }
            catch (Win32Exception exception) when (exception.NativeErrorCode == ErrorCancelled)
            {
                // L'utilisateur a cliqué sur Non dans la fenêtre UAC Windows.
                Report(DeclinedMessage);
                return;
            }
            catch (Exception exception) when (exception is not OperationCanceledException)
            {
                Report($"Erreur lors de l'installation de VB-CABLE : {exception.Message}");
                return;
            }

            if (exitCode != 0 && exitCode != InstallSuccessRebootRequired)
            {
                Report($"Installation de VB-CABLE terminée avec le code {exitCode}.");
                return;
            }

            // Rafraîchit la détection juste après l'installation, sans redémarrer RRR Compagnon.
            bool detected = false;
            for (int attempt = 0; attempt < _detectionPollAttempts && !cancellationToken.IsCancellationRequested; attempt++)
            {
                if (_virtualCableDetector())
                {
                    detected = true;
                    break;
                }

                if (attempt + 1 < _detectionPollAttempts)
                {
                    await Task.Delay(_detectionPollInterval, cancellationToken);
                }
            }

            if (detected)
            {
                _micRefreshRequested?.Invoke();
                Report("VB-CABLE installé : micro téléphone prêt sans redémarrer RRR Compagnon.");
                if (_restartRequiredDetector())
                {
                    Report(RestartRequiredMessage);
                    _noticeShower?.Invoke(RestartRequiredMessage);
                    keepNotice = true;
                }

                return;
            }

            if (_restartRequiredDetector())
            {
                Report(RestartRequiredMessage);
                _noticeShower?.Invoke(RestartRequiredMessage);
                keepNotice = true;
            }
            else
            {
                Report("VB-CABLE installé, mais « CABLE Input » n'est pas encore visible. Le micro s'activera à la prochaine détection.");
            }
        }
        finally
        {
            if (!keepNotice)
            {
                _noticeClearer?.Invoke();
            }
        }
    }

    internal static VbcableStartupAction Decide(bool virtualCablePresent, bool installerPresent)
    {
        if (virtualCablePresent)
        {
            return VbcableStartupAction.AlreadyInstalled;
        }

        return installerPresent ? VbcableStartupAction.Install : VbcableStartupAction.MissingInstaller;
    }

    internal static string GetDefaultBundledDirectory() =>
        Path.Combine(AppContext.BaseDirectory, "ThirdParty", "VBCABLE");

    internal static string? FindInstaller(string bundledDirectory)
    {
        if (string.IsNullOrWhiteSpace(bundledDirectory) || !Directory.Exists(bundledDirectory))
        {
            return null;
        }

        string installerPath = Path.Combine(bundledDirectory, InstallerFileName);
        return File.Exists(installerPath) ? installerPath : null;
    }

    internal static ProcessStartInfo BuildInstallStartInfo(string installerPath) => new()
    {
        FileName = installerPath,
        Arguments = InstallerArguments,
        WorkingDirectory = Path.GetDirectoryName(installerPath) ?? AppContext.BaseDirectory,
        UseShellExecute = true,
        Verb = "runas",
        WindowStyle = ProcessWindowStyle.Hidden,
    };

    internal static bool IsRestartRequired()
    {
        try
        {
            using RegistryKey? sessionManager = Registry.LocalMachine.OpenSubKey(
                @"SYSTEM\CurrentControlSet\Control\Session Manager");
            if (sessionManager?.GetValue("PendingFileRenameOperations") is string[] { Length: > 0 })
            {
                return true;
            }
        }
        catch
        {
        }

        try
        {
            using RegistryKey? rebootPending = Registry.LocalMachine.OpenSubKey(
                @"SOFTWARE\Microsoft\Windows\CurrentVersion\Component Based Servicing\RebootPending");
            if (rebootPending is not null)
            {
                return true;
            }
        }
        catch
        {
        }

        return false;
    }

    private static async Task<int> RunInstallerAsync(string installerPath)
    {
        using Process? installer = Process.Start(BuildInstallStartInfo(installerPath));
        if (installer is null)
        {
            return -1;
        }

        await installer.WaitForExitAsync();
        return installer.ExitCode;
    }

    public void Dispose()
    {
        _disposed = true;
    }

    private void Report(string message)
    {
        Console.WriteLine(message);
        _statusReporter?.Invoke(message);
    }
}
