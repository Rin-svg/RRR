using System.ComponentModel;
using System.Diagnostics;
using Rrr.Companion;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class VbcableRuntimeManagerTests : IDisposable
{
    private readonly List<string> _tempDirectories = [];

    public void Dispose()
    {
        foreach (string directory in _tempDirectories)
        {
            try
            {
                Directory.Delete(directory, recursive: true);
            }
            catch
            {
            }
        }
    }

    private string CreateBundledDirectory(bool withInstaller)
    {
        string directory = Path.Combine(Path.GetTempPath(), $"rrr-vbcable-{Guid.NewGuid():N}");
        Directory.CreateDirectory(directory);
        _tempDirectories.Add(directory);
        if (withInstaller)
        {
            File.WriteAllText(Path.Combine(directory, VbcableRuntimeManager.InstallerFileName), "stub");
        }

        return directory;
    }

    [Fact]
    public void DefaultBundledDirectoryPointsToThirdPartyVbcable()
    {
        string directory = VbcableRuntimeManager.GetDefaultBundledDirectory();
        Assert.Equal(Path.Combine(AppContext.BaseDirectory, "ThirdParty", "VBCABLE"), directory);
    }

    [Fact]
    public void FindsEmbeddedInstallerWhenPresent()
    {
        string directory = CreateBundledDirectory(withInstaller: true);
        string? installer = VbcableRuntimeManager.FindInstaller(directory);
        Assert.Equal(Path.Combine(directory, "VBCABLE_Setup_x64.exe"), installer);
    }

    [Fact]
    public void ReturnsNullWhenEmbeddedInstallerIsMissing()
    {
        string directory = CreateBundledDirectory(withInstaller: false);
        Assert.Null(VbcableRuntimeManager.FindInstaller(directory));
        Assert.Null(VbcableRuntimeManager.FindInstaller(Path.Combine(directory, "absent")));
    }

    [Fact]
    public void DecidesActionFromCablePresenceAndInstallerPresence()
    {
        Assert.Equal(VbcableStartupAction.AlreadyInstalled, VbcableRuntimeManager.Decide(virtualCablePresent: true, installerPresent: true));
        Assert.Equal(VbcableStartupAction.AlreadyInstalled, VbcableRuntimeManager.Decide(virtualCablePresent: true, installerPresent: false));
        Assert.Equal(VbcableStartupAction.Install, VbcableRuntimeManager.Decide(virtualCablePresent: false, installerPresent: true));
        Assert.Equal(VbcableStartupAction.MissingInstaller, VbcableRuntimeManager.Decide(virtualCablePresent: false, installerPresent: false));
    }

    [Fact]
    public void InstallStartInfoUsesSilentArgumentsAndUac()
    {
        string installer = Path.Combine(CreateBundledDirectory(withInstaller: true), "VBCABLE_Setup_x64.exe");
        ProcessStartInfo startInfo = VbcableRuntimeManager.BuildInstallStartInfo(installer);

        Assert.Equal(installer, startInfo.FileName);
        Assert.Equal("-i -h", startInfo.Arguments);
        Assert.True(startInfo.UseShellExecute);
        Assert.Equal("runas", startInfo.Verb);
    }

    [Fact]
    public async Task DoesNothingWhenCableIsAlreadyPresent()
    {
        string directory = CreateBundledDirectory(withInstaller: true);
        List<string> statuses = [];
        int installerCalls = 0;
        int refreshCalls = 0;
        using VbcableRuntimeManager manager = new(
            bundledDirectory: directory,
            statusReporter: statuses.Add,
            virtualCableDetector: () => true,
            installerRunner: _ =>
            {
                installerCalls++;
                return Task.FromResult(0);
            },
            micRefreshRequested: () => refreshCalls++);

        await manager.EnsureInstalledAsync(CancellationToken.None);

        Assert.Equal(0, installerCalls);
        Assert.Equal(0, refreshCalls);
        Assert.Contains(statuses, status => status.Contains("déjà présent"));
    }

    [Fact]
    public async Task InstallsSilentlyThenRefreshesMicroWithoutRestart()
    {
        string directory = CreateBundledDirectory(withInstaller: true);
        List<string> statuses = [];
        List<string> notices = [];
        string? installedPath = null;
        bool cablePresent = false;
        int refreshCalls = 0;
        using VbcableRuntimeManager manager = new(
            bundledDirectory: directory,
            statusReporter: statuses.Add,
            noticeShower: notices.Add,
            noticeClearer: () => notices.Add("<clear>"),
            virtualCableDetector: () => cablePresent,
            installerRunner: path =>
            {
                installedPath = path;
                cablePresent = true;
                return Task.FromResult(0);
            },
            micRefreshRequested: () => refreshCalls++,
            restartRequiredDetector: () => false,
            detectionPollInterval: TimeSpan.FromMilliseconds(1),
            detectionPollAttempts: 3);

        await manager.EnsureInstalledAsync(CancellationToken.None);

        Assert.Equal(Path.Combine(directory, "VBCABLE_Setup_x64.exe"), installedPath);
        Assert.Equal(1, refreshCalls);
        Assert.Equal(VbcableRuntimeManager.PreparingNotice, notices[0]);
        Assert.Contains(statuses, status => status.Contains("micro téléphone prêt"));
        Assert.DoesNotContain(notices, notice => notice.Contains("Redémarrez"));
    }

    [Fact]
    public async Task ReportsMissingEmbeddedInstallerWhenCableIsAbsent()
    {
        string directory = CreateBundledDirectory(withInstaller: false);
        List<string> statuses = [];
        int installerCalls = 0;
        using VbcableRuntimeManager manager = new(
            bundledDirectory: directory,
            statusReporter: statuses.Add,
            virtualCableDetector: () => false,
            installerRunner: _ =>
            {
                installerCalls++;
                return Task.FromResult(0);
            });

        await manager.EnsureInstalledAsync(CancellationToken.None);

        Assert.Equal(0, installerCalls);
        Assert.Contains(statuses, status => status.Contains("ThirdParty\\VBCABLE\\"));
    }

    [Fact]
    public async Task ContinuesNormallyWhenUserDeclinesUac()
    {
        string directory = CreateBundledDirectory(withInstaller: true);
        List<string> statuses = [];
        List<string> notices = [];
        int refreshCalls = 0;
        using VbcableRuntimeManager manager = new(
            bundledDirectory: directory,
            statusReporter: statuses.Add,
            noticeShower: notices.Add,
            noticeClearer: () => notices.Add("<clear>"),
            virtualCableDetector: () => false,
            installerRunner: _ => Task.FromException<int>(new Win32Exception(1223)),
            micRefreshRequested: () => refreshCalls++,
            restartRequiredDetector: () => false);

        await manager.EnsureInstalledAsync(CancellationToken.None);

        Assert.Equal(0, refreshCalls);
        Assert.Contains(statuses, status => status == VbcableRuntimeManager.DeclinedMessage);
        Assert.Equal("<clear>", notices.Last());
    }

    [Fact]
    public async Task ShowsRestartMessageWhenWindowsRequiresReboot()
    {
        string directory = CreateBundledDirectory(withInstaller: true);
        List<string> statuses = [];
        List<string> notices = [];
        using VbcableRuntimeManager manager = new(
            bundledDirectory: directory,
            statusReporter: statuses.Add,
            noticeShower: notices.Add,
            noticeClearer: () => notices.Add("<clear>"),
            virtualCableDetector: () => false,
            installerRunner: _ => Task.FromResult(3010),
            restartRequiredDetector: () => true,
            detectionPollInterval: TimeSpan.FromMilliseconds(1),
            detectionPollAttempts: 2);

        await manager.EnsureInstalledAsync(CancellationToken.None);

        Assert.Contains(statuses, status => status.Contains("Redémarrez votre PC"));
        Assert.Contains(VbcableRuntimeManager.RestartRequiredMessage, notices);
        Assert.DoesNotContain("<clear>", notices);
    }
}
