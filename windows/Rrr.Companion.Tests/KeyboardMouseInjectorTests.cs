using Rrr.Companion.Injection;
using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class KeyboardMouseInjectorTests
{
    [Fact]
    public void KeyboardAppliesPressedAndReleasedScanCodes()
    {
        FakeSender sender = new();
        KeyboardMouseInjector injector = new(sender);

        injector.ApplyKeyboard(new KeyboardState(0x03, new byte[] { 0x04 }));
        Assert.NotEmpty(sender.Batches);
        int firstCount = sender.Batches[0].Length;

        injector.ApplyKeyboard(new KeyboardState(0, new byte[] { 0x05 }));
        Assert.True(sender.Batches.Count >= 2);
        Assert.True(sender.Batches[1].Length >= 2);

        injector.ReleaseAll();
        Assert.True(sender.Batches[^1].Length >= 1);
    }

    [Fact]
    public void MouseSendsRelativeDeltaAndWheel()
    {
        FakeSender sender = new();
        KeyboardMouseInjector injector = new(sender);

        injector.ApplyMouse(new MouseState(0x01, 10, 20, 120, -120));
        Assert.NotEmpty(sender.Batches);

        injector.ApplyMouse(new MouseState(0x01, 10, 20, 120, -120));
        Assert.Equal(1, sender.Batches.Count);

        injector.ApplyMouse(new MouseState(0x00, 30, 40, 240, 0));
        Assert.True(sender.Batches.Count >= 2);
    }

    private sealed class FakeSender : IWin32InputSender
    {
        public List<INPUT[]> Batches { get; } = new();

        public void Send(INPUT[] inputs) => Batches.Add(inputs.ToArray());
    }
}
