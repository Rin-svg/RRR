using System.Runtime.Versioning;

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
            await using UdpCompanionServer udpServer = new();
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
