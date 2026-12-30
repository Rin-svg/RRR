using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using Rrr.Companion;
using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

/// <summary>
/// Tests de conformité au cahier des charges technique complet (étapes C, F, G, H, I, J, M, O).
/// </summary>
public sealed class SpecComplianceTests
{
    // ── Étape C : durée minimale d'appui 34 ms (§3.4) ─────────────────────────
    [Fact]
    public void MinPressFilter_HoldsBurstFor34Ms_AndKeepsTwoTapsDistinct()
    {
        long now = 100;
        MinPressDurationFilter filter = new(MinPressDurationFilter.MinPressDurationMs, () => now);

        RrrGamepadState down = new(Buttons: 1, Dpad: 0, 0, 0, 0, 0, 0, 0);
        RrrGamepadState up = new(Buttons: 0, Dpad: 0, 0, 0, 0, 0, 0, 0);

        Assert.Equal(1, filter.FilterGamepad(down).Single().Buttons);
        now = 105;
        Assert.Equal(1, filter.FilterGamepad(up).Single().Buttons);
        Assert.Equal(29, filter.NextDueDelayMs());

        now = 133;
        Assert.Null(filter.FlushGamepadDue());
        now = 134;
        Assert.Equal(0, filter.FlushGamepadDue()!.Buttons);

        // Deux taps rapides restent deux taps distincts.
        now = 200;
        Assert.Equal(1, filter.FilterGamepad(down).Single().Buttons);
        now = 205;
        Assert.Equal(1, filter.FilterGamepad(up).Single().Buttons);
        now = 210;
        List<RrrGamepadState> secondTap = filter.FilterGamepad(down);
        Assert.Equal(2, secondTap.Count);
        Assert.Equal(0, secondTap[0].Buttons);
        Assert.Equal(1, secondTap[1].Buttons);

        // Combo rapide Carré (0x04) → Croix (0x01) : le relâchement en attente de Carré
        // est vidé avant l'appui de Croix pour éviter un appui simultané fantôme.
        now = 300;
        RrrGamepadState squareDown = new(Buttons: 0x0004, Dpad: 0, 0, 0, 0, 0, 0, 0);
        RrrGamepadState crossDown = new(Buttons: 0x0001, Dpad: 0, 0, 0, 0, 0, 0, 0);
        Assert.Equal(0x0004, filter.FilterGamepad(squareDown).Single().Buttons);
        now = 305;
        Assert.Equal(0x0004, filter.FilterGamepad(up).Single().Buttons);
        now = 315;
        List<RrrGamepadState> combo = filter.FilterGamepad(crossDown);
        Assert.Equal(2, combo.Count);
        Assert.Equal(0, combo[0].Buttons);
        Assert.Equal(0x0001, combo[1].Buttons);

        // ReleaseAll (ClearAll) annule immédiatement toute attente.
        now = 320;
        filter.FilterGamepad(up);
        filter.ClearAll();
        Assert.Null(filter.NextDueDelayMs());
    }

    [Fact]
    public void MinPressFilter_DpadDirectionChangeIsImmediate_OnlyNeutralDelayed()
    {
        long now = 0;
        MinPressDurationFilter filter = new(MinPressDurationFilter.MinPressDurationMs, () => now);

        Assert.Equal(1, filter.FilterGamepad(new(0, 1, 0, 0, 0, 0, 0, 0)).Single().Dpad);
        now = 5;
        Assert.Equal(3, filter.FilterGamepad(new(0, 3, 0, 0, 0, 0, 0, 0)).Single().Dpad);
        now = 10;
        Assert.Equal(3, filter.FilterGamepad(new(0, 0, 0, 0, 0, 0, 0, 0)).Single().Dpad);
        now = 39;
        Assert.Equal(0, filter.FlushGamepadDue()!.Dpad);
    }

    [Fact]
    public void MinPressFilter_KeyboardModifierFlushedBeforeNextKey()
    {
        long now = 0;
        MinPressDurationFilter filter = new(MinPressDurationFilter.MinPressDurationMs, () => now);

        _ = filter.FilterKeyboard(new RrrKeyboardState(0x02, []));
        now = 5;
        Assert.Equal(0x02, filter.FilterKeyboard(new RrrKeyboardState(0x00, [])).Single().Modifiers);

        now = 10;
        List<RrrKeyboardState> next = filter.FilterKeyboard(new RrrKeyboardState(0x00, [0x04]));
        Assert.Equal(2, next.Count);
        Assert.Equal(0x00, next[0].Modifiers);
        Assert.Empty(next[0].Usages);
        Assert.Equal([0x04], next[1].Usages);
    }

    // ── Étape F : souris sans saut après coupure (§10.3) ──────────────────────
    [Fact]
    public void MouseNoJumpAfterReset_AndDroppedPacketStillRecovers()
    {
        List<int> deltasX = [];
        using WindowsInputInjector injector = new((inputs, count) =>
        {
            for (int i = 0; i < count; i++)
            {
                if (inputs[i].Type == 0 && (inputs[i].Data.Mouse.Flags & 0x0001) != 0)
                {
                    deltasX.Add(inputs[i].Data.Mouse.X);
                }
            }
        });

        injector.Apply(new RrrMouseState(0, 1000, 0, 0, 0));
        injector.ResetMouseReference();
        injector.Apply(new RrrMouseState(0, 1500, 0, 0, 0));
        Assert.Empty(deltasX);

        injector.Apply(new RrrMouseState(0, 1510, 0, 0, 0));
        Assert.Equal([10], deltasX);

        // Paquet isolé perdu : 1240 -> 1265 donne +25.
        deltasX.Clear();
        injector.ResetMouseReference();
        injector.Apply(new RrrMouseState(0, 1240, 0, 0, 0));
        injector.Apply(new RrrMouseState(0, 1265, 0, 0, 0));
        Assert.Equal([25], deltasX);

        // ShouldResyncReference ne doit plus avaler un retour à (0, 0).
        Assert.False(RrrMouseSmoothing.ShouldResyncReference(true, 100, 0, 0, 0));
        Assert.True(RrrMouseSmoothing.ShouldResyncReference(false, 100, 0, 0, 0));
    }

    // ── Étape G : demi-tour en Bluetooth (§5.6) ───────────────────────────────
    [Fact]
    public void RfcommMouseSmoother_UTurnFlushesOppositeRemainder_WithZeroNetSum()
    {
        List<int> injectedX = [];
        using WindowsInputInjector injector = new((inputs, count) =>
        {
            for (int i = 0; i < count; i++)
            {
                if (inputs[i].Type == 0 && (inputs[i].Data.Mouse.Flags & 0x0001) != 0)
                {
                    injectedX.Add(inputs[i].Data.Mouse.X);
                }
            }
        });

        injector.Apply(new RrrMouseState(0, 0, 0, 0, 0), smoothLargeMoves: true);
        injector.Apply(new RrrMouseState(0, 80, 0, 0, 0), smoothLargeMoves: true);
        injector.Apply(new RrrMouseState(0, 0, 0, 0, 0), smoothLargeMoves: true);
        while (injector.DrainSmoothedMouseStep(elapsedMs: 1))
        {
        }

        Assert.Contains(injectedX, dx => dx > 0);
        Assert.Contains(injectedX, dx => dx < 0);
        Assert.Equal(0, injectedX.Sum());
    }

    // ── Étape M : décision pure bandeau administrateur (§10.5) ────────────────
    [Theory]
    [InlineData(true, false, true, true)]
    [InlineData(true, true, true, false)]
    [InlineData(true, false, false, false)]
    [InlineData(false, false, true, false)]
    public void ElevationGuard_PureDecision(bool kbMouse, bool selfElevated, bool fgElevated, bool expected)
    {
        Assert.Equal(expected, ElevationGuard.ShouldShowElevationBanner(kbMouse, selfElevated, fgElevated));
    }

    // ── Étape O : diagnostics de latence p50/p95 (§12.1) ──────────────────────
    [Fact]
    public void LatencyStats_ComputesP50P95_AndLocalInjectionStaysFast()
    {
        LatencyStats stats = new(capacity: 100);
        for (int i = 1; i <= 100; i++)
        {
            stats.Record(i);
        }

        LatencySnapshot snap = stats.GetSnapshot();
        Assert.Equal(100, snap.Count);
        Assert.Equal(50.0, snap.P50Ms!.Value, 1.0);
        Assert.Equal(95.0, snap.P95Ms!.Value, 1.0);

        using WindowsInputInjector fake = new((_, _) => { });
        Stopwatch sw = Stopwatch.StartNew();
        for (int i = 0; i < 100; i++)
        {
            fake.Apply(new RrrMouseState(0, i * 5, i * 2, 0, 0));
        }

        sw.Stop();
        // Seuil large anti-flaky : 100 injections locales factices < 500 ms.
        Assert.True(sw.ElapsedMilliseconds < 500, $"Injection trop lente : {sw.ElapsedMilliseconds} ms");
    }

    // ── Étapes I & J : remplacement même PairingId, plusieurs téléphones simultanés, manette conservée 30 s ─
    [Fact]
    public async Task SamePhoneReplacesAndReusesGamepad_OtherPhoneOpensOwnSession_Close0x00Disposes()
    {
        string tempDir = Path.Combine(Path.GetTempPath(), $"rrr-spec-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        string storePath = Path.Combine(tempDir, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(15));

        int createdCount = 0;
        int disposedCount = 0;

        PairingStore pairings = new(storePath);
        PairingCodeManager pairingCodes = new(() => "123456");

        await using UdpCompanionServer server = new(
            port: 0,
            pairings: pairings,
            pairingCodes: pairingCodes,
            gamepadInjectorFactory: _ =>
            {
                Interlocked.Increment(ref createdCount);
                return new CountingGamepadInjector(() => Interlocked.Increment(ref disposedCount));
            });

        Task serverTask = server.RunAsync(cancellation.Token);
        try
        {
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);
            byte[] phoneAId = [.. Enumerable.Repeat((byte)0xA1, 16)];
            byte[] phoneBId = [.. Enumerable.Repeat((byte)0xB2, 16)];

            using UdpClient phoneA1 = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher cipherA1 = await HandshakeAsync(phoneA1, companion, phoneAId, "123456", cancellation.Token);
            await phoneA1.SendAsync(cipherA1.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Xbox]), companion, cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await phoneA1.ReceiveAsync(cancellation.Token)).Buffer).Type);
            // Envoyer un STATE pour marquer la session active (comme un vrai téléphone).
            await phoneA1.SendAsync(cipherA1.Seal(RrrMessageType.State, new byte[14] { 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 }), companion, cancellation.Token);
            await Task.Delay(30, cancellation.Token);
            Assert.Equal(1, createdCount);
            Assert.Equal(0, disposedCount);

            // Autre téléphone -> accepté en même temps, avec sa propre session et sa propre manette.
            using UdpClient phoneB = new(new IPEndPoint(IPAddress.Loopback, 0));
            string codeB = pairingCodes.GetActiveCode();
            using RrrSessionCipher cipherB = await HandshakeAsync(phoneB, companion, phoneBId, codeB, cancellation.Token);
            await phoneB.SendAsync(cipherB.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Xbox]), companion, cancellation.Token);
            byte[] busyBytes = (await phoneB.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(cipherB.TryOpen(busyBytes, out RrrPacket? busyPacket, out _));
            Assert.Equal(RrrMessageType.Ready, busyPacket!.Type);
            Assert.Equal(2, createdCount);
            Assert.Equal(0, disposedCount);

            // Même téléphone (phoneAId) -> remplace et réutilise la manette parquée !
            using UdpClient phoneA2 = new(new IPEndPoint(IPAddress.Loopback, 0));
            byte[]? secretBytes = pairings.Load(phoneAId);
            Assert.NotNull(secretBytes);
            string secretA = Convert.ToHexStringLower(secretBytes);
            using RrrSessionCipher cipherA2 = await HandshakeAsync(phoneA2, companion, phoneAId, secretA, cancellation.Token);
            await phoneA2.SendAsync(cipherA2.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Xbox]), companion, cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await phoneA2.ReceiveAsync(cancellation.Token)).Buffer).Type);
            Assert.Equal(2, createdCount);
            Assert.Equal(0, disposedCount);

            // CLOSE 0x03 (abandon) -> conserve la manette parquée.
            await phoneA2.SendAsync(cipherA2.Seal(RrrMessageType.Close, [0x03]), companion, cancellation.Token);
            await Task.Delay(100, cancellation.Token);
            Assert.Equal(0, disposedCount);

            // Reprise après CLOSE 0x03 -> toujours 1 création !
            using UdpClient phoneA3 = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher cipherA3 = await HandshakeAsync(phoneA3, companion, phoneAId, secretA, cancellation.Token);
            await phoneA3.SendAsync(cipherA3.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Xbox]), companion, cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await phoneA3.ReceiveAsync(cancellation.Token)).Buffer).Type);
            Assert.Equal(2, createdCount);
            Assert.Equal(0, disposedCount);

            // CLOSE 0x00 (utilisateur) -> détruit immédiatement la manette virtuelle !
            await phoneA3.SendAsync(cipherA3.Seal(RrrMessageType.Close, [0x00]), companion, cancellation.Token);
            await WaitForAsync(() => disposedCount == 1, cancellation.Token);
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

    // ── Étape H : Bluetooth veilleur 1 s si maintenu, 5 s au repos (§7.2) ─────
    [Fact]
    public void BluetoothWatchdogConstants_MatchSpec()
    {
        Assert.Equal(TimeSpan.FromSeconds(1), UdpCompanionServer.BluetoothHeldWatchdogTimeout);
        Assert.Equal(TimeSpan.FromSeconds(5), UdpCompanionServer.BluetoothIdleWatchdogTimeout);
        Assert.Equal(TimeSpan.FromSeconds(30), UdpCompanionServer.GamepadParkDuration);
    }

    private static async Task<RrrSessionCipher> HandshakeAsync(
        UdpClient phone,
        IPEndPoint companion,
        byte[] pairingId,
        string secret,
        CancellationToken token)
    {
        byte[] helloPayload = new byte[34];
        helloPayload[0] = 1;
        helloPayload[1] = 1;
        pairingId.CopyTo(helloPayload.AsSpan(2));
        byte[] hello = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
        await phone.SendAsync(hello, companion, token);
        byte[] helloAck = (await phone.ReceiveAsync(token)).Buffer;
        uint sessionId = RrrFrame.Decode(helloAck).SessionId;

        using JpakeParticipant phoneJpake = new(JpakeRole.Phone, sessionId, hello, helloAck, secret);
        await phone.SendAsync(phoneJpake.CreateStage01(), companion, token);
        byte[] stage02 = (await phone.ReceiveAsync(token)).Buffer;
        await phone.SendAsync(phoneJpake.ProcessStage02(stage02), companion, token);
        await phone.SendAsync(phoneJpake.CreateStage04(), companion, token);
        phoneJpake.VerifyStage05((await phone.ReceiveAsync(token)).Buffer);
        return RrrSessionCipher.FromPrk(sessionId, RrrSessionRole.Phone, phoneJpake.SessionKeys.Prk);
    }

    private static async Task WaitForAsync(Func<bool> condition, CancellationToken token)
    {
        Stopwatch watch = Stopwatch.StartNew();
        while (!condition())
        {
            if (watch.Elapsed > TimeSpan.FromSeconds(5))
            {
                throw new Xunit.Sdk.XunitException("Condition non atteinte en 5 s.");
            }

            await Task.Delay(10, token);
        }
    }

    private sealed class CountingGamepadInjector(Action onDispose) : IRrrGamepadInjector
    {
        public void Apply(RrrGamepadState state)
        {
        }

        public void ReleaseAll()
        {
        }

        public void Dispose() => onDispose();
    }
}
