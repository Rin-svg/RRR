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
        Assert.True(GameAudioLoopbackSender.IsSubscribePacket(Encoding.ASCII.GetBytes("SUB mode=usb")));
        Assert.True(GameAudioLoopbackSender.IsUnsubscribePacket(Encoding.ASCII.GetBytes("RRR_AUD0")));
        Assert.True(GameAudioLoopbackSender.IsUnsubscribePacket(Encoding.ASCII.GetBytes("UNSUB")));
        Assert.Equal(45802, GameAudioLoopbackSender.DefaultPort);
        Assert.Equal(48_000, GameAudioLoopbackSender.OutputSampleRate);
        Assert.Equal(2, GameAudioLoopbackSender.OutputChannels);
        Assert.Equal(5, GameAudioLoopbackSender.FrameDurationMs);
        Assert.Equal(240, GameAudioLoopbackSender.FrameSamplesPerChannel);
        Assert.Equal(960, GameAudioLoopbackSender.FrameBytes);
        Assert.Equal(994, GameAudioLoopbackSender.PacketBytes);
        Assert.Equal(256 * 1024, GameAudioLoopbackSender.SocketSendBufferBytes);
    }

    [Fact]
    public void ProtocolV2SealsOpensAndRejectsTamperingAndWrongSession()
    {
        byte[] prk = Enumerable.Range(1, 32).Select(i => (byte)i).ToArray();
        using RrrSessionCipher cipher = RrrSessionCipher.FromPrk(42u, RrrSessionRole.Pc, prk);
        byte[] audioKey = cipher.CopyAudioKey();
        Assert.Equal(32, audioKey.Length);

        byte[] pcm = Enumerable.Range(0, GameAudioProtocol.FramePcmBytes).Select(i => (byte)(i & 0xff)).ToArray();
        byte[] packet = new byte[GameAudioProtocol.AudioPacketBytes];
        int len = GameAudioProtocol.SealPacket(
            audioKey, 42u, GameAudioProtocol.TypeAudio, GameAudioProtocol.FlagStart,
            7u, 7u * 240u, pcm, packet, fromPhone: false);
        Assert.Equal(994, len);
        Assert.True(len < GameAudioProtocol.MaxPacketBytes);

        byte[] plain = new byte[GameAudioProtocol.FramePcmBytes];
        Assert.True(GameAudioProtocol.TryOpenPacket(audioKey, 42u, packet, plain, out AudioPacketHeader h, out int plainLen, fromPhone: false));
        Assert.Equal(GameAudioProtocol.TypeAudio, h.Type);
        Assert.Equal(7u, h.Sequence);
        Assert.Equal(GameAudioProtocol.FramePcmBytes, plainLen);
        Assert.Equal(pcm, plain);

        // Mauvaise direction, mauvaise session, falsification -> rejetés.
        Assert.False(GameAudioProtocol.TryOpenPacket(audioKey, 42u, packet, plain, out _, out _, fromPhone: true));
        Assert.False(GameAudioProtocol.TryOpenPacket(audioKey, 99u, packet, plain, out _, out _, fromPhone: false));
        byte[] tampered = (byte[])packet.Clone();
        tampered[30] ^= 0x01;
        Assert.False(GameAudioProtocol.TryOpenPacket(audioKey, 42u, tampered, plain, out _, out _, fromPhone: false));

        // Marqueur silence = 34 octets.
        byte[] silPkt = new byte[GameAudioProtocol.SilencePacketBytes];
        int silLen = GameAudioProtocol.SealPacket(audioKey, 42u, GameAudioProtocol.TypeSilence, 0, 8u, 8u * 240u, ReadOnlySpan<byte>.Empty, silPkt, fromPhone: false);
        Assert.Equal(34, silLen);
        Assert.True(GameAudioProtocol.TryOpenPacket(audioKey, 42u, silPkt, plain, out AudioPacketHeader sh, out int spl, fromPhone: false));
        Assert.Equal(GameAudioProtocol.TypeSilence, sh.Type);
        Assert.Equal(0, spl);

        // Détection de version incompatible.
        Assert.True(GameAudioProtocol.HasKnownMagicButWrongVersion([0x52, 0x99, 0, 0]));
    }

    [Fact]
    public void DownmixesSurroundToStereoPreservingSpatializationAndDroppingLfe()
    {
        // 5.1 : LFE seul -> silence stéréo.
        GameAudioLoopbackSender.DownmixToStereo([0f, 0f, 0f, 1f, 0f, 0f], out float l, out float r);
        Assert.Equal(0f, l, 5);
        Assert.Equal(0f, r, 5);

        // 5.1 : avant gauche seul -> l > r (r == 0).
        GameAudioLoopbackSender.DownmixToStereo([1f, 0f, 0f, 0f, 0f, 0f], out l, out r);
        Assert.True(l > 0.3f && r == 0f, $"l={l}, r={r}");

        // 5.1 : dialogue central -> l == r.
        GameAudioLoopbackSender.DownmixToStereo([0f, 0f, 1f, 0f, 0f, 0f], out l, out r);
        Assert.Equal(l, r, 5);
        Assert.True(l > 0.2f);

        // 5.1 / 7.1 : gain unitaire.
        GameAudioLoopbackSender.DownmixToStereo([1f, 1f, 1f, 1f, 1f, 1f], out l, out r);
        Assert.Equal(1f, l, 4);
        Assert.Equal(1f, r, 4);
        GameAudioLoopbackSender.DownmixToStereo([1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f], out l, out r);
        Assert.Equal(1f, l, 4);
        Assert.Equal(1f, r, 4);
    }

    [Fact]
    public void ResamplesStereoAcrossBufferBoundary()
    {
        float[] src1 = [0f, 0f, 1f, -1f]; // 2 paires L/R
        float[] src2 = [1f, -1f, 0f, 0f];
        double pos = 0;
        float prevL = 0f, prevR = 0f;
        short[] dst = new short[16];
        int n1 = GameAudioLoopbackSender.ResampleStereoLinear(src1, 0.5, ref pos, ref prevL, ref prevR, dst);
        Assert.Equal(4, n1); // 2 paires
        Assert.Equal((short)0, dst[0]);
        Assert.Equal((short)0, dst[1]);
        Assert.Equal((short)16384, dst[2]);
        Assert.Equal((short)-16384, dst[3]);
        int n2 = GameAudioLoopbackSender.ResampleStereoLinear(src2, 0.5, ref pos, ref prevL, ref prevR, dst);
        Assert.Equal(8, n2); // 4 paires
        Assert.Equal((short)32767, dst[0]);
        Assert.Equal((short)-32767, dst[1]);
    }

    [Fact]
    public void FramePacerSpacesFramesAtTenMillis()
    {
        using System.Threading.CancellationTokenSource cancellation = new();
        GameAudioLoopbackSender.FramePacer pacer = new(10);

        System.Diagnostics.Stopwatch watch = System.Diagnostics.Stopwatch.StartNew();
        pacer.WaitForNextFrame(cancellation.Token);
        long firstMs = watch.ElapsedMilliseconds;
        Assert.True(firstMs < 50, $"Première trame immédiate attendue (mesuré {firstMs} ms)");

        for (int i = 0; i < 4; i++)
        {
            pacer.WaitForNextFrame(cancellation.Token);
        }

        long elapsedMs = watch.ElapsedMilliseconds;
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
        float[] source1 = [0f, 1f];
        float[] source2 = [1f, 0f];
        double position = 0;
        float previous = 0f;
        short[] output = new short[16];

        int produced1 = GameAudioLoopbackSender.ResampleLinear(source1, 0.5, ref position, ref previous, output);
        Assert.Equal(2, produced1);
        Assert.Equal((short)0, output[0]);
        Assert.Equal((short)16384, output[1]);
        Assert.Equal(-1.0, position, 6);
        Assert.Equal(1f, previous);

        int produced2 = GameAudioLoopbackSender.ResampleLinear(source2, 0.5, ref position, ref previous, output);
        Assert.Equal(4, produced2);
        Assert.Equal((short)32767, output[0]);
        Assert.Equal((short)32767, output[1]);
        Assert.Equal((short)32767, output[2]);
        Assert.Equal((short)16384, output[3]);
    }

    [Fact]
    public void ParsesPhoneDiagnosticsAndWritesSequenceHeader()
    {
        byte[] header = new byte[4];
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

        byte[] legacy = Encoding.ASCII.GetBytes("RRR_DIAG rx=5 lost=0 under=0 over=0");
        Assert.True(GameAudioLoopbackSender.TryParseDiagnostics(legacy, out GameAudioDiagnostics old));
        Assert.Equal(5, old.Received);
        Assert.Equal(0, old.ElapsedMs);
        Assert.False(old.Startup);

        byte[] startReport = Encoding.ASCII.GetBytes("RRR_DIAG rx=5 lost=0 under=1 over=1 ms=1500 min=0 max=70 start=1");
        Assert.True(GameAudioLoopbackSender.TryParseDiagnostics(startReport, out GameAudioDiagnostics started));
        Assert.True(started.Startup);
        Assert.Equal(1500, started.ElapsedMs);
        Assert.Equal(70, started.MaxBufferMs);
        Assert.False(GameAudioLoopbackSender.TryParseDiagnostics("RRR_AUD1"u8, out _));

        byte[] extended = Encoding.ASCII.GetBytes(
            "RRR_DIAG rx=500 lost=2 ooo=3 under=1 audunder=4 over=0 rep=0 plc=2 ms=5000 min=40 max=80 buf=58 tgt=60 tbuf=80 ratio=-420 route=wired prof=usb start=0");
        Assert.True(GameAudioLoopbackSender.TryParseDiagnostics(extended, out GameAudioDiagnostics ext));
        Assert.Equal(500, ext.Received);
        Assert.Equal(2, ext.Lost);
        Assert.Equal(3, ext.OutOfOrder);
        Assert.Equal(1, ext.Underruns);
        Assert.Equal(4, ext.AudioTrackUnderruns);
        Assert.Equal(2, ext.ConcealedFrames);
        Assert.Equal(58, ext.BufferMs);
        Assert.Equal(60, ext.TargetBufferMs);
        Assert.Equal(80, ext.TrackBufferMs);
        Assert.Equal(-420, ext.DriftPpm);
        Assert.Equal("wired", ext.OutputRoute);
        Assert.Equal("usb", ext.Profile);
    }

    [Fact]
    public void RingBufferIsBoundedAndDropsOldestSamples()
    {
        GameAudioLoopbackSender.PcmRingBuffer ring = new(capacitySamples: 100, trimHighSamples: 80, trimTargetSamples: 40);
        short[] chunk1 = Enumerable.Range(1, 60).Select(i => (short)i).ToArray();
        short[] chunk2 = Enumerable.Range(61, 40).Select(i => (short)i).ToArray();

        ring.Write(chunk1);
        Assert.Equal(60, ring.AvailableSamples);
        Assert.Equal(0, ring.Overflows);

        ring.Write(chunk2);
        Assert.Equal(40, ring.AvailableSamples);
        Assert.True(ring.Overflows >= 1);

        short[] outBuf = new short[40];
        Assert.Equal(40, ring.Read(outBuf));
        Assert.Equal((short)61, outBuf[0]);
        Assert.Equal((short)100, outBuf[39]);
        Assert.Equal(0, ring.AvailableSamples);
    }

    [Fact]
    public void DownmixesSurroundChannelsWithItuCoefficientsAndDropsLfe()
    {
        float[] lfeOnly51 = [0f, 0f, 0f, 1.0f, 0f, 0f];
        Assert.Equal(0f, GameAudioLoopbackSender.DownmixToMono(lfeOnly51), 5);
        Assert.Equal(1f, GameAudioLoopbackSender.DownmixToMono([1f, 1f, 1f, 1f, 1f, 1f]), 4);
        float center = GameAudioLoopbackSender.DownmixToMono([0f, 0f, 1f, 0f, 0f, 0f]);
        float rear = GameAudioLoopbackSender.DownmixToMono([0f, 0f, 0f, 0f, 1f, 0f]);
        Assert.True(center > rear * 1.9f, $"center={center}, rear={rear}");
        Assert.Equal(0f, GameAudioLoopbackSender.DownmixToMono([0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f]), 5);
        Assert.Equal(1f, GameAudioLoopbackSender.DownmixToMono([1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f]), 4);
    }

    [Fact]
    public void AntiAliasFilterAttenuatesHighFrequencyBeforeDownsampling()
    {
        const double srcRate = 96_000.0;
        GameAudioLoopbackSender.BiquadLowPass filter = new(srcRate, 20_000.0);

        double lowEnergy = 0.0;
        double highEnergy = 0.0;
        for (int i = 0; i < 4000; i++)
        {
            float filteredLow = filter.Process(MathF.Sin((float)(2.0 * Math.PI * 1_000.0 * i / srcRate)));
            if (i >= 1000) lowEnergy += filteredLow * filteredLow;
        }

        filter = new(srcRate, 20_000.0);
        for (int i = 0; i < 4000; i++)
        {
            float filteredHigh = filter.Process(MathF.Sin((float)(2.0 * Math.PI * 40_000.0 * i / srcRate)));
            if (i >= 1000) highEnergy += filteredHigh * filteredHigh;
        }

        Assert.True(lowEnergy > 1400.0, $"1 kHz trop atténué: {lowEnergy}");
        Assert.True(highEnergy < 40.0, $"40 kHz insuffisamment atténué: {highEnergy}");
    }

    [Fact]
    public void SoftLimiterAndStereoTestToneGeneratorBehaveCleanly()
    {
        long clipped = 0;
        Assert.Equal(0.5f, GameAudioLoopbackSender.SoftLimit(0.5f, ref clipped), 6);
        Assert.Equal(0, clipped);
        float limited = GameAudioLoopbackSender.SoftLimit(2.5f, ref clipped);
        Assert.True(limited > 0.90f && limited <= 1.0f, $"limited={limited}");
        Assert.Equal(1, clipped);
        Assert.Equal(0f, GameAudioLoopbackSender.SoftLimit(float.NaN, ref clipped));

        // Sinusoïde stéréo 1 kHz continue sur deux trames de 5 ms (240 échantillons/canal = 5 périodes exactes).
        double phase = 0.0;
        short[] frame1 = new short[GameAudioLoopbackSender.FrameSamples];
        short[] frame2 = new short[GameAudioLoopbackSender.FrameSamples];
        GameAudioLoopbackSender.GenerateTestToneFrame(frame1, ref phase);
        GameAudioLoopbackSender.GenerateTestToneFrame(frame2, ref phase);
        Assert.Equal((short)0, frame1[0]);
        Assert.Equal(frame1[0], frame1[1]);
        Assert.True(Math.Abs(frame2[0]) <= 2, $"continuité phase: frame2[0]={frame2[0]}");
        Assert.True(frame1.Max() >= GameAudioLoopbackSender.TestToneAmplitude - 5);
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
