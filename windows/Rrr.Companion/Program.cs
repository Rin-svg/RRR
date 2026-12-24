using Rrr.Companion;
using Rrr.Companion.Injection;
using Rrr.Companion.Security;
using System.Net;
using Rrr.Companion.Injection;
using Rrr.Companion.Security;
using System.Net;

CompanionHost host = new(
    new PairingStore(),
    new CompanionInputInjector(),
    IPAddress.Any,
    45800);
host.Start();
host.Server.BeginPairing();
Console.WriteLine($"RRR companion listening on UDP 45800. Pairing code: {host.Server.PairingCode}");
Console.WriteLine("Press Ctrl+C to stop.");

ManualResetEventSlim wait = new(false);
Console.CancelKeyPress += (_, e) =>
{
    e.Cancel = true;
    wait.Set();
};
wait.Wait();
host.Dispose();
