using System.Diagnostics;
using System.Net.NetworkInformation;
using System.Runtime.Versioning;
using System.Text.RegularExpressions;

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
        bool usb = false;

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
                else if (IsUsbInterface(nic))
                {
                    usb = true;
                }
            }
        }
        catch
        {
            wifi = true;
        }

        // Loopback/RNDIS peuvent ne pas être signalés de manière uniforme :
        // UDP 45800 écoute sur toutes les interfaces (0.0.0.0:45800).
        return new TransportAvailability(wifi, usb, bluetoothServerReady);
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

                    return IsUsbInterface(nic) ? "USB" : "Wi-Fi";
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
               text.Contains("Tether", StringComparison.OrdinalIgnoreCase);
    }

    public static FirewallCheckResult CheckUdpFirewall(int port = UdpPort)
    {
        try
        {
            string exePath = Environment.ProcessPath ?? string.Empty;
            string escapedExe = exePath.Replace("'", "''");
            string script =
                "$blocked = $false; " +
                "$allowed = $false; " +
                "$profiles = Get-NetFirewallProfile -ErrorAction SilentlyContinue | Where-Object { $_.Enabled }; " +
                "if (-not $profiles) { Write-Output 'OK|Pare-feu Windows désactivé'; exit 0 }; " +
                "$activeCats = @(Get-NetConnectionProfile -ErrorAction SilentlyContinue | ForEach-Object { $_.NetworkCategory.ToString() }); " +
                "$exe = '" + escapedExe + "'; " +
                "$rules = Get-NetFirewallRule -Direction Inbound -Enabled True -ErrorAction SilentlyContinue; " +
                "foreach ($r in $rules) { " +
                "  $pf = $r | Get-NetFirewallPortFilter -ErrorAction SilentlyContinue; " +
                "  $af = $r | Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue; " +
                "  $matchesExe = ($exe -ne '' -and $af.Program -and ($af.Program -ieq $exe)); " +
                "  $matchesPort = ($pf.Protocol -eq 'UDP' -and ($pf.LocalPort -contains '" + port + "' -or $pf.LocalPort -eq 'Any')); " +
                "  if ($matchesExe -and ($pf.Protocol -eq 'UDP' -or $pf.Protocol -eq 'Any')) { " +
                "    $profStr = $r.Profile.ToString(); " +
                "    $profHit = ($profStr -match 'Any') -or ($activeCats.Count -eq 0) -or (@($activeCats | Where-Object { $profStr -match $_ }).Count -gt 0); " +
                "    if ($profHit) { if ($r.Action -eq 'Block') { $blocked = $true } elseif ($r.Action -eq 'Allow') { $allowed = $true } } " +
                "  } elseif (-not $matchesExe -and $matchesPort -and $af.Program -eq 'Any' -and $r.Action -eq 'Allow') { " +
                "    $profStr = $r.Profile.ToString(); " +
                "    $profHit = ($profStr -match 'Any') -or ($activeCats.Count -eq 0) -or (@($activeCats | Where-Object { $profStr -match $_ }).Count -gt 0); " +
                "    if ($profHit) { $allowed = $true } " +
                "  } " +
                "}; " +
                "if ($blocked) { Write-Output 'BLOCK|Règle de blocage active' } " +
                "elseif ($allowed) { Write-Output 'OK|Port UDP autorisé' } " +
                "else { Write-Output 'UNKNOWN|Aucune règle entrante trouvée' }";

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
            if (lastLine.StartsWith("BLOCK|", StringComparison.OrdinalIgnoreCase))
            {
                return new FirewallCheckResult(
                    true,
                    $"Pare-feu Windows : blocage détecté pour le port entrant UDP {port}. Autorisez Rrr.Companion.exe ou UDP {port}.");
            }

            if (lastLine.StartsWith("UNKNOWN|", StringComparison.OrdinalIgnoreCase))
            {
                return new FirewallCheckResult(
                    true,
                    $"Pare-feu Windows : aucune règle entrante trouvée pour le port UDP {port}. Autorisez Rrr.Companion.exe dans le pare-feu Windows si le téléphone ne répond pas.");
            }

            if (lastLine.StartsWith("OK|", StringComparison.OrdinalIgnoreCase))
            {
                string detail = Regex.Replace(lastLine[3..], @"\s+", " ").Trim();
                return new FirewallCheckResult(false, $"Pare-feu Windows : {detail} (UDP {port}).");
            }

            return new FirewallCheckResult(false, $"Port UDP {port} : écoute sur 0.0.0.0:{port}.");
        }
        catch
        {
            return new FirewallCheckResult(false, $"Port UDP {port} : écoute sur 0.0.0.0:{port} (pare-feu non vérifié).");
        }
    }
}
