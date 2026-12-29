using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Security.Principal;

namespace Rrr.Companion.Input;

/// <summary>
/// Détection des fenêtres Windows exécutées en administrateur (§10.5).
/// SendInput étant silencieusement bloqué par Windows UIPI vers une fenêtre élevée,
/// le compagnon avertit l'utilisateur et propose de se relancer en administrateur (runas),
/// sans jamais s'élever automatiquement.
/// </summary>
[SupportedOSPlatform("windows")]
internal static class ElevationGuard
{
    public const int CheckIntervalMs = 1_000;
    private const uint ProcessQueryLimitedInformation = 0x1000;
    private const uint TokenQuery = 0x0008;
    private const int TokenElevationClass = 20;

    /// <summary>Décision pure et testable : faut-il afficher le bandeau d'élévation ?</summary>
    public static bool ShouldShowElevationBanner(
        bool isKeyboardOrMouseSession,
        bool companionIsElevated,
        bool foregroundIsElevated) =>
        isKeyboardOrMouseSession && !companionIsElevated && foregroundIsElevated;

    public static bool IsCurrentProcessElevated()
    {
        try
        {
            using WindowsIdentity identity = WindowsIdentity.GetCurrent();
            WindowsPrincipal principal = new(identity);
            return principal.IsInRole(WindowsBuiltInRole.Administrator);
        }
        catch
        {
            return false;
        }
    }

    public static bool IsForegroundWindowElevated()
    {
        nint hwnd = GetForegroundWindow();
        if (hwnd == 0)
        {
            return false;
        }

        _ = GetWindowThreadProcessId(hwnd, out uint pid);
        if (pid == 0)
        {
            return false;
        }

        nint processHandle = OpenProcess(ProcessQueryLimitedInformation, false, pid);
        if (processHandle == 0)
        {
            // Accès refusé sur un processus non-system peut indiquer un processus élevé.
            return Marshal.GetLastWin32Error() == 5;
        }

        try
        {
            if (!OpenProcessToken(processHandle, TokenQuery, out nint tokenHandle))
            {
                return Marshal.GetLastWin32Error() == 5;
            }

            try
            {
                int elevationSize = sizeof(int);
                nint elevationPtr = Marshal.AllocHGlobal(elevationSize);
                try
                {
                    if (GetTokenInformation(tokenHandle, TokenElevationClass, elevationPtr, elevationSize, out _))
                    {
                        return Marshal.ReadInt32(elevationPtr) != 0;
                    }

                    return false;
                }
                finally
                {
                    Marshal.FreeHGlobal(elevationPtr);
                }
            }
            finally
            {
                CloseHandle(tokenHandle);
            }
        }
        finally
        {
            CloseHandle(processHandle);
        }
    }

    [DllImport("user32.dll")]
    private static extern nint GetForegroundWindow();

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(nint hWnd, out uint lpdwProcessId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern nint OpenProcess(uint dwDesiredAccess, bool bInheritHandle, uint dwProcessId);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool OpenProcessToken(nint processHandle, uint desiredAccess, out nint tokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool GetTokenInformation(
        nint tokenHandle,
        int tokenInformationClass,
        nint tokenInformation,
        int tokenInformationLength,
        out int returnLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(nint hObject);
}
