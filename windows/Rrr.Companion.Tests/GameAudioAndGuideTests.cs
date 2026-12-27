using System.Net;
using System.Net.Sockets;
using System.Text;
using Rrr.Companion;
using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class GameAudioAndGuideTests
{
    [Fact]
    public void DetectsVirtualCableToPreventFeedbackLoop()
    {
        Assert.True(GameAudioLoopbackSender.IsVirtualCableDeviceName("CABLE Input (VB-Audio Virtual Cable)"));
        Assert.True(GameAudioLoopbackSender.IsVirtualCableDeviceName("VB-Cable Output"));
        Assert.False(GameAudioLoopbackSender.IsVirtualCableDeviceName("Haut-parleurs (2- Realtek(R) Audio)"));
    }

    [Fact]
    public void RecognizesSubscribeAndUnsubscribeTokens()
    {
        Assert.True(GameAudioLoopbackSender.IsSubscribePacket(Encoding.ASCII.GetBytes("RRR_AUD1")));
        Assert.True(GameAudioLoopbackSender.IsUnsubscribePacket(Encoding.ASCII.GetBytes("RRR_AUD0")));
        Assert.False(GameAudioLoopbackSender.IsSubscribePacket(Encoding.ASCII.GetBytes("RRR_AUD0")));
        Assert.Equal(45802, GameAudioLoopbackSender.DefaultPort);
        Assert.Equal(48_000, GameAudioLoopbackSender.OutputSampleRate);
        Assert.Equal(960, GameAudioLoopbackSender.FrameBytes);
        Assert.Equal(964, GameAudioLoopbackSender.PacketBytes);
        Assert.Equal(256 * 1024, GameAudioLoopbackSender.SocketSendBufferBytes);
    }

    [Fact]
    public void FramePacerSpacesFramesAtTenMillis()
    {
        using System.Threading.CancellationTokenSource cancellation = new();
        GameAudioLoopbackSender.FramePacer pacer = new(GameAudioLoopbackSender.FrameDurationMs);

        System.Diagnostics.Stopwatch watch = System.Diagnostics.Stopwatch.StartNew();
        pacer.WaitForNextFrame(cancellation.Token);
        long firstMs = watch.ElapsedMilliseconds;
        Assert.True(firstMs < 50, $"Première trame immédiate attendue (mesuré {firstMs} ms)");

        for (int i = 0; i < 4; i++)
        {
            pacer.WaitForNextFrame(cancellation.Token);
        }

        long elapsedMs = watch.ElapsedMilliseconds;
        // 4 trames espacées de 10 ms : au moins ~35 ms, sans blocage excessif.
        Assert.True(elapsedMs >= 30, $"Cadence trop rapide (mesuré {elapsedMs} ms)");
        Assert.True(elapsedMs < 500, $"Cadence trop lente (mesuré {elapsedMs} ms)");
    }

    [Fact]
    public void FramePacerStopsWhenCancelled()
    {
        using System.Threading.CancellationTokenSource cancellation = new();
        cancellation.Cancel();
        GameAudioLoopbackSender.FramePacer pacer = new(GameAudioLoopbackSender.FrameDurationMs);
        System.Diagnostics.Stopwatch watch = System.Diagnostics.Stopwatch.StartNew();
        pacer.WaitForNextFrame(cancellation.Token);
        pacer.WaitForNextFrame(cancellation.Token);
        Assert.True(watch.ElapsedMilliseconds < 100);
    }

    [Fact]
    public void ConvertsFloatToPcm16WithStrictSaturation()
    {
        Assert.Equal((short)0, GameAudioLoopbackSender.FloatToPcm16(0f));
        Assert.Equal((short)32767, GameAudioLoopbackSender.FloatToPcm16(1f));
        Assert.Equal((short)32767, GameAudioLoopbackSender.FloatToPcm16(12.5f));
        Assert.Equal((short)0, GameAudioLoopbackSender.FloatToPcm16(float.PositiveInfinity));
        Assert.Equal((short)-32767, GameAudioLoopbackSender.FloatToPcm16(-1f));
        Assert.Equal((short)-32767, GameAudioLoopbackSender.FloatToPcm16(-9f));
        Assert.Equal((short)0, GameAudioLoopbackSender.FloatToPcm16(float.NaN));
        Assert.Equal((short)16384, GameAudioLoopbackSender.FloatToPcm16(0.5f));
    }

    [Fact]
    public void ResamplesLinearlyAcrossBufferBoundary()
    {
        // Source 0, 1 -> 2 échantillons ; pas 0,5 simule une montée en fréquence (48 kHz -> 96 kHz).
        float[] source1 = [0f, 1f];
        float[] source2 = [1f, 0f];
        double position = 0;
        float previous = 0f;
        short[] output = new short[16];

        int produced1 = GameAudioLoopbackSender.ResampleLinear(source1, 0.5, ref position, ref previous, output);
        Assert.Equal(2, produced1); // positions 0 et 0,5
        Assert.Equal((short)0, output[0]);
        Assert.Equal((short)16384, output[1]);
        Assert.Equal(-1.0, position, 6);
        Assert.Equal(1f, previous);

        int produced2 = GameAudioLoopbackSender.ResampleLinear(source2, 0.5, ref position, ref previous, output);
        Assert.Equal(4, produced2); // positions -1, -0,5, 0, 0,5
        Assert.Equal((short)32767, output[0]);
        Assert.Equal((short)32767, output[1]);
        Assert.Equal((short)32767, output[2]);
        Assert.Equal((short)16384, output[3]);
    }

    [Fact]
    public void ParsesPhoneDiagnosticsAndWritesSequenceHeader()
    {
        byte[] header = new byte[GameAudioLoopbackSender.HeaderBytes];
        GameAudioLoopbackSender.WriteSequenceHeader(header, 0x01020304);
        Assert.Equal((byte)0x04, header[0]);
        Assert.Equal((byte)0x01, header[3]);

        byte[] report = Encoding.ASCII.GetBytes("RRR_DIAG rx=120 lost=3 under=1 over=2 ms=18500 min=20 max=95 start=0");
        Assert.True(GameAudioLoopbackSender.IsDiagnosticPacket(report));
        Assert.True(GameAudioLoopbackSender.TryParseDiagnostics(report, out GameAudioDiagnostics diagnostics));
        Assert.Equal(120, diagnostics.Received);
        Assert.Equal(3, diagnostics.Lost);
        Assert.Equal(1, diagnostics.Underruns);
        Assert.Equal(2, diagnostics.Overflows);
        Assert.Equal(18500, diagnostics.ElapsedMs);
        Assert.Equal(20, diagnostics.MinBufferMs);
        Assert.Equal(95, diagnostics.MaxBufferMs);
        Assert.False(diagnostics.Startup);
        // Ancien format sans les champs de tampon : valeurs par défaut.
        byte[] legacy = Encoding.ASCII.GetBytes("RRR_DIAG rx=5 lost=0 under=0 over=0");
        Assert.True(GameAudioLoopbackSender.TryParseDiagnostics(legacy, out GameAudioDiagnostics old));
        Assert.Equal(5, old.Received);
        Assert.Equal(0, old.ElapsedMs);
        Assert.False(old.Startup);
        // Marqueur de démarrage.
        byte[] startReport = Encoding.ASCII.GetBytes("RRR_DIAG rx=5 lost=0 under=1 over=1 ms=1500 min=0 max=70 start=1");
        Assert.True(GameAudioLoopbackSender.TryParseDiagnostics(startReport, out GameAudioDiagnostics started));
        Assert.True(started.Startup);
        Assert.Equal(1500, started.ElapsedMs);
        Assert.Equal(70, started.MaxBufferMs);
        Assert.False(GameAudioLoopbackSender.TryParseDiagnostics("RRR_AUD1"u8, out _));
    }

    [Fact]
    public void BuildsWinPlusGShortcutInProperOrder()
    {
        WindowsInputInjector.INPUT[] events = WindowsInputInjector.BuildXboxGameBarShortcutEvents();
        Assert.Equal(4, events.Length);
        // Win down (extended scancode 0x5B), G down (scancode 0x22), G up, Win up
        Assert.Equal((ushort)0x5b, events[0].Data.Keyboard.ScanCode);
        Assert.Equal((uint)(0x0001 | 0x0008), events[0].Data.Keyboard.Flags);
        Assert.Equal((ushort)0x22, events[1].Data.Keyboard.ScanCode);
        Assert.Equal((uint)0x0008, events[1].Data.Keyboard.Flags);
        Assert.Equal((ushort)0x22, events[2].Data.Keyboard.ScanCode);
        Assert.Equal((uint)(0x0002 | 0x0008), events[2].Data.Keyboard.Flags);
        Assert.Equal((ushort)0x5b, events[3].Data.Keyboard.ScanCode);
        Assert.Equal((uint)(0x0001 | 0x0002 | 0x0008), events[3].Data.Keyboard.Flags);
    }

    [Fact]
    public async Task GuideButtonTriggersGameBarShortcutOncePerRisingEdge()
    {
        string tempDir = Path.Combine(Path.GetTempPath(), $"rrr-guide-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        string storePath = Path.Combine(tempDir, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(10));
        int shortcutCount = 0;

        await using UdpCompanionServer server = new(
            port: 0,
            pairings: new PairingStore(storePath),
            pairingCodes: new PairingCodeManager(() => "123456"),
            gamepadInjectorFactory: _ => new NoOpGamepadInjector(),
            gameBarShortcutSender: () => Interlocked.Increment(ref shortcutCount));

        Task serverTask = server.RunAsync(cancellation.Token);
        try
        {
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher cipher = await HandshakeHelperAsync(phone, companion, "123456", cancellation.Token);

            await phone.SendAsync(cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Ps5]), companion, cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await phone.ReceiveAsync(cancellation.Token)).Buffer).Type);

            byte[] guideDown = [0x01, 0x04, 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
            byte[] guideUp = [0x01, 0x00, 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];

            // Maintien : 2 trames GUIDE=1 -> 1 seul Win+G !
            await phone.SendAsync(cipher.Seal(RrrMessageType.State, guideDown), companion, cancellation.Token);
            await phone.SendAsync(cipher.Seal(RrrMessageType.State, guideDown), companion, cancellation.Token);
            await Task.Delay(80, cancellation.Token);
            Assert.Equal(1, Volatile.Read(ref shortcutCount));

            // Relâchement puis nouvel appui -> 2e Win+G !
            await phone.SendAsync(cipher.Seal(RrrMessageType.State, guideUp), companion, cancellation.Token);
            await phone.SendAsync(cipher.Seal(RrrMessageType.State, guideDown), companion, cancellation.Token);
            await Task.Delay(80, cancellation.Token);
            Assert.Equal(2, Volatile.Read(ref shortcutCount));

            // Option désactivée -> aucun déclenchement supplémentaire.
            server.GuideGameBarShortcutEnabled = false;
            await phone.SendAsync(cipher.Seal(RrrMessageType.State, guideUp), companion, cancellation.Token);
            await phone.SendAsync(cipher.Seal(RrrMessageType.State, guideDown), companion, cancellation.Token);
            await Task.Delay(80, cancellation.Token);
            Assert.Equal(2, Volatile.Read(ref shortcutCount));
        }
        finally
        {
            cancellation.Cancel();
            try { await serverTask; } catch (OperationCanceledException) { }
            Directory.Delete(tempDir, recursive: true);
        }
    }

    private static async Task<RrrSessionCipher> HandshakeHelperAsync(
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
        public void Apply(RrrGamepadState state) { }
        public void ReleaseAll() { }
        public void Dispose() { }
    }
}
