using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Text.RegularExpressions;
using Rrr.Companion;
using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

/// <summary>
/// Diagnostics de la manette virtuelle (R9) : compteurs d'appuis, de relâchements, de
/// pertes (doublons, hors ordre, numéros manquants, trames corrompues, états malformés),
/// veilleur de libération et journal horodaté borné.
/// </summary>
public sealed class GamepadDiagnosticsTests
{
    [Fact]
    public async Task DiagnosticsCountPressReleaseDropsAndKeepTimestampedJournal()
    {
        string tempDir = Path.Combine(Path.GetTempPath(), $"rrr-diag-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        string storePath = Path.Combine(tempDir, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(15));

        await using UdpCompanionServer server = new(
            port: 0,
            pairings: new PairingStore(storePath),
            pairingCodes: new PairingCodeManager(() => "123456"),
            gamepadInjectorFactory: _ => new NoOpGamepadInjector());

        Task serverTask = server.RunAsync(cancellation.Token);
        try
        {
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher cipher = await HandshakeAsync(phone, companion, "123456", cancellation.Token);

            await phone.SendAsync(
                cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Ps4]),
                companion,
                cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await phone.ReceiveAsync(cancellation.Token)).Buffer).Type);

            GamepadDiagnostics opened = server.GetGamepadDiagnostics();
            Assert.True(opened.Active);
            Assert.Equal("Ps4", opened.ProfileName);
            Assert.Contains(opened.RecentEvents, entry => entry.EndsWith("OPEN Ps4 (Ps4)"));

            // Appui A (0x0001) puis relâchement.
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, GamepadPayload(buttons: 0x0001)),
                companion,
                cancellation.Token);
            await WaitForAsync(() => server.GetGamepadDiagnostics().StateReceivedCount >= 1, cancellation.Token);
            GamepadDiagnostics afterDown = server.GetGamepadDiagnostics();
            Assert.Equal(1, afterDown.ButtonDownCount);
            Assert.Equal(0, afterDown.ButtonUpCount);
            Assert.Contains(afterDown.RecentEvents, entry => entry.EndsWith("Appui A"));

            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, GamepadPayload(buttons: 0x0000)),
                companion,
                cancellation.Token);
            await WaitForAsync(() => server.GetGamepadDiagnostics().StateReceivedCount >= 2, cancellation.Token);
            GamepadDiagnostics afterUp = server.GetGamepadDiagnostics();
            Assert.Equal(1, afterUp.ButtonUpCount);
            Assert.Contains(afterUp.RecentEvents, entry => entry.EndsWith("Relâchement A"));

            // Doublon : la même trame renvoyée est ignorée et comptée.
            byte[] duplicate = cipher.Seal(RrrMessageType.State, GamepadPayload(buttons: 0x0004));
            await phone.SendAsync(duplicate, companion, cancellation.Token);
            await WaitForAsync(() => server.GetGamepadDiagnostics().StateReceivedCount >= 3, cancellation.Token);
            await phone.SendAsync(duplicate, companion, cancellation.Token);
            await WaitForAsync(() => server.GetGamepadDiagnostics().StaleFramesDropped >= 1, cancellation.Token);
            Assert.Contains(server.GetGamepadDiagnostics().RecentEvents, entry => entry.Contains("hors ordre"));

            // Perte : on scelle deux trames, on n'envoie que la seconde -> un numéro manquant.
            _ = cipher.Seal(RrrMessageType.State, GamepadPayload(buttons: 0x0004));
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, GamepadPayload(buttons: 0x0008)),
                companion,
                cancellation.Token);
            await WaitForAsync(() => server.GetGamepadDiagnostics().FramesMissed >= 1, cancellation.Token);

            // STATE malformé (trop court) : rejeté, compté et journalisé.
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, [0x01, 0x00]),
                companion,
                cancellation.Token);
            await WaitForAsync(() => server.GetGamepadDiagnostics().MalformedStatesRejected >= 1, cancellation.Token);

            GamepadDiagnostics final = server.GetGamepadDiagnostics();
            // A appuyé puis relâché ; X appuyé (0x0004) ; relâchement X + appui Y (0x0008).
            Assert.Equal(3, final.ButtonDownCount);
            Assert.Equal(2, final.ButtonUpCount);
            Assert.Equal(4, final.StateReceivedCount);
            Assert.Equal(1, final.StaleFramesDropped);
            Assert.Equal(1, final.FramesMissed);
            Assert.Equal(1, final.MalformedStatesRejected);
            Assert.NotEmpty(final.RecentEvents);
            Assert.All(
                final.RecentEvents,
                entry => Assert.Matches(new Regex(@"^\d{2}:\d{2}:\d{2}\.\d{3} "), entry));
            Assert.Contains(final.RecentEvents, entry => entry.Contains("STATE malformé rejeté"));
        }
        finally
        {
            cancellation.Cancel();
            try
            {
                await serverTask;
            }
            catch (OperationCanceledException)
            {
            }

            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public async Task WatchdogKeepsHeldButtonsThroughShortJitterThenReleasesAfter250ms()
    {
        string tempDir = Path.Combine(Path.GetTempPath(), $"rrr-watchdog-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        string storePath = Path.Combine(tempDir, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(15));

        await using UdpCompanionServer server = new(
            port: 0,
            pairings: new PairingStore(storePath),
            pairingCodes: new PairingCodeManager(() => "123456"),
            gamepadInjectorFactory: _ => new NoOpGamepadInjector());

        Task serverTask = server.RunAsync(cancellation.Token);
        try
        {
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher cipher = await HandshakeAsync(phone, companion, "123456", cancellation.Token);

            await phone.SendAsync(
                cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Ps4]),
                companion,
                cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await phone.ReceiveAsync(cancellation.Token)).Buffer).Type);

            // État tenu renvoyé toutes les 60 ms pendant ~600 ms : jamais de faux relâchement.
            for (int i = 0; i < 10; i++)
            {
                await phone.SendAsync(
                    cipher.Seal(RrrMessageType.State, GamepadPayload(buttons: 0x0001)),
                    companion,
                    cancellation.Token);
                await Task.Delay(60, cancellation.Token);
            }

            await WaitForAsync(() => server.GetGamepadDiagnostics().StateReceivedCount >= 10, cancellation.Token);
            Assert.Equal(0, server.GetGamepadDiagnostics().WatchdogReleaseCount);

            // Silence au-delà de 250 ms : le veilleur relâche et le journalise.
            await WaitForAsync(() => server.GetGamepadDiagnostics().WatchdogReleaseCount >= 1, cancellation.Token);
            GamepadDiagnostics released = server.GetGamepadDiagnostics();
            Assert.Contains(released.RecentEvents, entry => entry.Contains("Veilleur"));
        }
        finally
        {
            cancellation.Cancel();
            try
            {
                await serverTask;
            }
            catch (OperationCanceledException)
            {
            }

            Directory.Delete(tempDir, recursive: true);
        }
    }

    /// <summary>STATE manette : schéma 0x01 + boutons (BE16), D-Pad, sticks (BE16), gâchettes.</summary>
    private static byte[] GamepadPayload(ushort buttons = 0, byte dpad = 0, short leftX = 0, short leftY = 0)
    {
        byte[] payload = new byte[14];
        payload[0] = 0x01;
        BinaryPrimitives.WriteUInt16BigEndian(payload.AsSpan(1, 2), buttons);
        payload[3] = dpad;
        BinaryPrimitives.WriteInt16BigEndian(payload.AsSpan(4, 2), leftX);
        BinaryPrimitives.WriteInt16BigEndian(payload.AsSpan(6, 2), leftY);
        return payload;
    }

    private static async Task WaitForAsync(Func<bool> condition, CancellationToken token)
    {
        System.Diagnostics.Stopwatch watch = System.Diagnostics.Stopwatch.StartNew();
        while (!condition())
        {
            if (watch.Elapsed > TimeSpan.FromSeconds(5))
            {
                throw new Xunit.Sdk.XunitException("Condition de diagnostic non atteinte en 5 s.");
            }

            await Task.Delay(10, token);
        }
    }

    private static async Task<RrrSessionCipher> HandshakeAsync(
        UdpClient phone,
        IPEndPoint companion,
        string code,
        CancellationToken token)
    {
        byte[] pairingId = [.. Enumerable.Repeat((byte)0x5a, 16)];
        byte[] helloPayload = new byte[34];
        helloPayload[0] = 1;
        helloPayload[1] = 1;
        pairingId.CopyTo(helloPayload.AsSpan(2));
        byte[] hello = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
        await phone.SendAsync(hello, companion, token);
        byte[] helloAck = (await phone.ReceiveAsync(token)).Buffer;
        uint sessionId = RrrFrame.Decode(helloAck).SessionId;

        using JpakeParticipant phoneJpake = new(JpakeRole.Phone, sessionId, hello, helloAck, code);
        await phone.SendAsync(phoneJpake.CreateStage01(), companion, token);
        byte[] stage02 = (await phone.ReceiveAsync(token)).Buffer;
        byte[] stage03 = phoneJpake.ProcessStage02(stage02);
        await phone.SendAsync(stage03, companion, token);
        await phone.SendAsync(phoneJpake.CreateStage04(), companion, token);
        phoneJpake.VerifyStage05((await phone.ReceiveAsync(token)).Buffer);
        return RrrSessionCipher.FromPrk(sessionId, RrrSessionRole.Phone, phoneJpake.SessionKeys.Prk);
    }

    private sealed class NoOpGamepadInjector : IRrrGamepadInjector
    {
        public void Apply(RrrGamepadState state)
        {
        }

        public void ReleaseAll()
        {
        }

        public void Dispose()
        {
        }
    }
}
