using MovoDesk.Core;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class ClipboardValidatorTests
{
    [Fact]
    public void IsValidTextPayload_AcceptsNormalAndRejectsOversizedOrEmpty()
    {
        Assert.True(ClipboardValidator.IsValidTextPayload("Hello MovoDesk clipboard!"));
        Assert.False(ClipboardValidator.IsValidTextPayload(""));
        Assert.False(ClipboardValidator.IsValidTextPayload(null));
        Assert.False(ClipboardValidator.IsValidTextPayload(new string('A', ClipboardValidator.MaxClipboardTextUtf8Bytes + 1)));
    }

    [Fact]
    public void IsValidPng_ValidatesSignatureAndSize()
    {
        byte[] validPng = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00];
        byte[] badHeader = [0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46];

        Assert.True(ClipboardValidator.IsValidPng(validPng));
        Assert.False(ClipboardValidator.IsValidPng(badHeader));
        Assert.False(ClipboardValidator.IsValidPng([0x89, 0x50]));
    }
}
