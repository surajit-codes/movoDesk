using MovoDesk.Core;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class OttUrlValidatorTests
{
    [Theory]
    [InlineData("youtube", "https://www.youtube.com")]
    [InlineData("prime_video", "https://www.primevideo.com")]
    [InlineData("netflix", "https://www.netflix.com")]
    [InlineData("hotstar", "https://www.hotstar.com")]
    [InlineData("spotify", "https://open.spotify.com")]
    public void TryResolveKnownApp_ReturnsExpectedHttpsUrl(string appId, string expected)
    {
        Assert.True(OttUrlValidator.TryResolveKnownApp(appId, out string url));
        Assert.Equal(expected, url);
    }

    [Theory]
    [InlineData("calc")]
    [InlineData("cmd.exe")]
    [InlineData("")]
    public void TryResolveKnownApp_RejectsUnknownIds(string appId)
    {
        Assert.False(OttUrlValidator.TryResolveKnownApp(appId, out _));
    }

    [Theory]
    [InlineData("https://example.com/watch")]
    [InlineData("https://www.twitch.tv/directory")]
    public void TryValidateHttpsUrl_AcceptsValidHttps(string raw)
    {
        Assert.True(OttUrlValidator.TryValidateHttpsUrl(raw, out string normalized));
        Assert.StartsWith("https://", normalized);
    }

    [Theory]
    [InlineData("http://example.com")]
    [InlineData("file:///C:/Windows/System32/cmd.exe")]
    [InlineData("javascript:alert(1)")]
    [InlineData("https://example.com/a b")]
    [InlineData("not a url")]
    public void TryValidateHttpsUrl_RejectsUnsafeOrNonHttps(string raw)
    {
        Assert.False(OttUrlValidator.TryValidateHttpsUrl(raw, out _));
    }
}
