using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.Versioning;
using System.Text.RegularExpressions;
using System.Threading;

namespace Rrr.Companion;

internal sealed record FirewallCheckResult(bool IsLikelyBlocked, string Summary);

internal sealed record TransportAvailability(bool WifiAvailable, bool UsbAvailable, bool BluetoothAvailable);

[SupportedOSPlatform("windows")]
internal static class NetworkEnvironment
{
    public const int UdpPort = 45800;

    public static TransportAvailability DetectTransports(bool bluetoothServerReady)
    {
        bool wifi = false;

        try
        {
            foreach (NetworkInterface nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up)
                {
                    continue;
                }

                if (nic.NetworkInterfaceType == NetworkInterfaceType.Wireless80211)
                {
                    wifi = true;
                }
            }
        }
        catch
        {
            wifi = true;
        }

        // UDP 45800 écoute sur toutes les interfaces (0.0.0.0:45800) : le partage de connexion
        // USB est immédiatement accepté dès le branchement du câble, même si l'interface RNDIS/NCM
        // n'est pas encore montée au démarrage.
        return new TransportAvailability(wifi, UsbAvailable: true, bluetoothServerReady);
    }

    public static string DetectUdpTransportMode(System.Net.IPAddress remoteAddress)
    {
        if (System.Net.IPAddress.IsLoopback(remoteAddress))
        {
            return "USB";
        }

        try
        {
            byte[] remoteBytes = remoteAddress.MapToIPv4().GetAddressBytes();
            foreach (NetworkInterface nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up)
                {
                    continue;
                }

                foreach (UnicastIPAddressInformation uni in nic.GetIPProperties().UnicastAddresses)
                {
                    if (uni.Address.AddressFamily != System.Net.Sockets.AddressFamily.InterNetwork)
                    {
                        continue;
                    }

                    byte[] localBytes = uni.Address.GetAddressBytes();
                    byte[] maskBytes = uni.IPv4Mask.GetAddressBytes();
                    if (maskBytes.Length != 4)
                    {
                        continue;
                    }

                    bool sameSubnet = true;
                    for (int i = 0; i < 4; i++)
                    {
                        if ((localBytes[i] & maskBytes[i]) != (remoteBytes[i] & maskBytes[i]))
                        {
                            sameSubnet = false;
                            break;
                        }
                    }

                    if (!sameSubnet)
                    {
                        continue;
                    }

                    // Plusieurs interfaces peuvent couvrir le même sous-réseau : l'USB prime.
                    if (IsUsbInterface(nic))
                    {
                        return "USB";
                    }
                }
            }
        }
        catch
        {
        }

        return "Wi-Fi";
    }

    public static bool IsUsbInterface(NetworkInterface nic)
    {
        string text = $"{nic.Name} {nic.Description}";
        return text.Contains("RNDIS", StringComparison.OrdinalIgnoreCase) ||
               text.Contains("USB", StringComparison.OrdinalIgnoreCase) ||
               text.Contains("Remote NDIS", StringComparison.OrdinalIgnoreCase) ||
               text.Contains("NCM", StringComparison.OrdinalIgnoreCase) ||
               text.Contains("Tether", StringComparison.OrdinalIgnoreCase);
    }

    private static string _replyPathWarning = string.Empty;

    /// <summary>Dernier écart constaté entre l'interface de réception et le routage sortant.</summary>
    public static string ReplyPathWarning => Volatile.Read(ref _replyPathWarning);

    /// <summary>
    /// Vérifie que la réponse à <paramref name="remoteAddress"/> sortira par la même interface
    /// que la requête reçue : on compare l'adresse du lien qui contient le téléphone à celle que
    /// Windows sélectionnerait pour lui répondre. Un écart révèle deux interfaces partageant le
    /// même sous-réseau (Wi-Fi et RNDIS) : la découverte serait alors répondue par le mauvais lien.
    /// </summary>
    public static void CheckDiscoveryReplyPath(IPAddress remoteAddress)
    {
        string? warning = DescribeReplyPathIssue(remoteAddress);
        if (warning is null)
        {
            // Non déterminable (pas de lien direct, erreur) : on conserve l'avertissement précédent.
            return;
        }

        Volatile.Write(ref _replyPathWarning, warning);
    }

    /// <summary>null = non déterminable, "" = conforme, sinon texte d'avertissement.</summary>
    private static string? DescribeReplyPathIssue(IPAddress remoteAddress)
    {
        try
        {
            if (remoteAddress.AddressFamily != AddressFamily.InterNetwork ||
                IPAddress.IsLoopback(remoteAddress))
            {
                return string.Empty;
            }

            byte[] remoteBytes = remoteAddress.GetAddressBytes();
            IPAddress? receivingLink = null;
            string receivingInterface = string.Empty;
            foreach (NetworkInterface nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up)
                {
                    continue;
                }

                foreach (UnicastIPAddressInformation uni in nic.GetIPProperties().UnicastAddresses)
                {
                    if (uni.Address.AddressFamily != AddressFamily.InterNetwork)
                    {
                        continue;
                    }

                    byte[] maskBytes = uni.IPv4Mask?.GetAddressBytes() ?? [];
                    if (maskBytes.Length != 4)
                    {
                        continue;
                    }

                    byte[] localBytes = uni.Address.GetAddressBytes();
                    bool sameSubnet = true;
                    for (int i = 0; i < 4; i++)
                    {
                        if ((localBytes[i] & maskBytes[i]) != (remoteBytes[i] & maskBytes[i]))
                        {
                            sameSubnet = false;
                            break;
                        }
                    }

                    if (!sameSubnet)
                    {
                        continue;
                    }

                    receivingLink = uni.Address;
                    receivingInterface = nic.Name;
                    break;
                }

                if (receivingLink is not null)
                {
                    break;
                }
            }

            if (receivingLink is null)
            {
                return null;
            }

            IPAddress outgoingSource;
            using (Socket probe = new(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp))
            {
                probe.Connect(new IPEndPoint(remoteAddress, 1));
                outgoingSource = ((IPEndPoint)probe.LocalEndPoint!).Address;
            }

            if (Equals(outgoingSource, receivingLink))
            {
                return string.Empty;
            }

            return $"Chemin de réponse UDP : la requête de {remoteAddress} arrive sur {receivingInterface} " +
                $"({receivingLink}) mais la réponse partirait de {outgoingSource}. Deux interfaces partagent " +
                "le même sous-réseau : la découverte peut sortir par le mauvais lien.";
        }
        catch
        {
            return null;
        }
    }

    public static FirewallCheckResult CheckUdpFirewall(int port = UdpPort)
    {
        try
        {
            string exePath = Environment.ProcessPath ?? string.Empty;
            string escapedExe = exePath.Replace("'", "''");
            string script =
                "$port = " + port + "; " +
                "$exe = '" + escapedExe + "'; " +
                "$profiles = Get-NetFirewallProfile -ErrorAction SilentlyContinue | Where-Object { $_.Enabled }; " +
                "if (-not $profiles) { Write-Output ('OK|Pare-feu Windows désactivé|'); exit 0 }; " +
                "$active = @(Get-NetConnectionProfile -ErrorAction SilentlyContinue); " +
                "if ($active.Count -eq 0) { Write-Output ('UNKNOWN|Aucun profil réseau actif sur ce PC|'); exit 0 }; " +
                "$allowedCats = @{}; $blockedCats = @{}; " +
                "$rules = Get-NetFirewallRule -Direction Inbound -Enabled True -ErrorAction SilentlyContinue; " +
                "foreach ($r in $rules) { " +
                "  $pf = $r | Get-NetFirewallPortFilter -ErrorAction SilentlyContinue; " +
                "  $af = $r | Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue; " +
                "  $matchesExe = ($exe -ne '' -and $af.Program -and ($af.Program -ieq $exe)); " +
                "  $matchesPort = ($pf.Protocol -eq 'UDP' -and ($pf.LocalPort -contains $port -or $pf.LocalPort -eq 'Any')); " +
                "  $relevant = ($matchesExe -and ($pf.Protocol -eq 'UDP' -or $pf.Protocol -eq 'Any')) -or ((-not $matchesExe) -and $matchesPort -and $af.Program -eq 'Any'); " +
                "  if (-not $relevant) { continue }; " +
                "  $profStr = $r.Profile.ToString(); " +
                "  foreach ($a in $active) { " +
                "    $cat = $a.NetworkCategory.ToString(); " +
                "    if (($profStr -match 'Any') -or ($profStr -match $cat)) { " +
                "      if ($r.Action -eq 'Block') { $blockedCats[$cat] = $true } elseif ($r.Action -eq 'Allow') { $allowedCats[$cat] = $true } " +
                "    } " +
                "  } " +
                "}; " +
                "$ctxParts = @(); $blockedList = @(); $gapList = @(); " +
                "foreach ($a in $active) { " +
                "  $cat = $a.NetworkCategory.ToString(); " +
                "  $ip = ''; " +
                "  $addr = Get-NetIPAddress -InterfaceAlias $a.InterfaceAlias -AddressFamily IPv4 -ErrorAction SilentlyContinue | Select-Object -First 1; " +
                "  if ($addr) { $ip = $addr.IPAddress }; " +
                "  $state = 'aucune règle'; " +
                "  if ($blockedCats[$cat]) { $state = 'BLOQUÉ'; $blockedList += ($a.InterfaceAlias + ' (' + $cat + ')') } " +
                "  elseif ($allowedCats[$cat]) { $state = 'autorisé' } " +
                "  else { $gapList += ($a.InterfaceAlias + ' (' + $cat + ')') }; " +
                "  $ctxParts += ($a.InterfaceAlias + ' ' + $ip + ' (' + $cat + ') : ' + $state) " +
                "}; " +
                "$ctx = ($ctxParts -join ' ; '); " +
                "if ($blockedList.Count -gt 0) { Write-Output ('BLOCK|Blocage sur ' + ($blockedList -join ', ') + '|' + $ctx) } " +
                "elseif ($gapList.Count -gt 0) { Write-Output ('UNKNOWN|Aucune règle entrante UDP ' + $port + ' sur ' + ($gapList -join ', ') + '|' + $ctx) } " +
                "else { Write-Output ('OK|Port UDP ' + $port + ' autorisé sur tous les profils actifs|' + $ctx) }";

            using Process? process = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -NonInteractive -WindowStyle Hidden -Command \"{script}\"",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            });
            if (process is null)
            {
                return new FirewallCheckResult(false, $"Port UDP {port} : état du pare-feu non vérifié.");
            }

            if (!process.WaitForExit(3500))
            {
                try { process.Kill(); } catch { }
                return new FirewallCheckResult(false, $"Port UDP {port} : vérification du pare-feu ignorée (délai dépassé).");
            }

            string output = process.StandardOutput.ReadToEnd().Trim();
            string lastLine = output.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries).LastOrDefault() ?? string.Empty;
            string[] fields = lastLine.Split('|');
            string status = fields.Length > 0 ? fields[0] : string.Empty;
            string detail = fields.Length > 1 ? Regex.Replace(fields[1], @"\s+", " ").Trim() : string.Empty;
            string context = fields.Length > 2 ? Regex.Replace(fields[2], @"\s+", " ").Trim() : string.Empty;
            string networks = string.IsNullOrEmpty(context) ? string.Empty : $" Réseaux : {context}.";
            if (status.Equals("BLOCK", StringComparison.OrdinalIgnoreCase))
            {
                return new FirewallCheckResult(
                    true,
                    $"Pare-feu Windows : {detail} pour l'entrée UDP {port}.{networks} Commande : {BuildUdpAllowCommand(port)}");
            }

            if (status.Equals("UNKNOWN", StringComparison.OrdinalIgnoreCase))
            {
                return new FirewallCheckResult(
                    true,
                    $"Pare-feu Windows : {detail}.{networks} Commande : {BuildUdpAllowCommand(port)}");
            }

            if (status.Equals("OK", StringComparison.OrdinalIgnoreCase))
            {
                return new FirewallCheckResult(false, $"Pare-feu Windows : {detail}.{networks}");
            }

            return new FirewallCheckResult(false, $"Port UDP {port} : écoute sur 0.0.0.0:{port}.");
        }
        catch
        {
            return new FirewallCheckResult(false, $"Port UDP {port} : écoute sur 0.0.0.0:{port} (pare-feu non vérifié).");
        }
    }

    /// <summary>Commande netsh prête à copier pour autoriser UDP 45800 sur réseau privé (étape Q).</summary>
    internal static string BuildUdpAllowCommand(int port = NetworkEnvironment.UdpPort) =>
        $"netsh advfirewall firewall add rule name=\"RRR Companion UDP {port}\" dir=in action=allow protocol=UDP localport={port} profile=private";
}
