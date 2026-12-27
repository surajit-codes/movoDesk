namespace MovoDesk.Core;

/// <summary>
/// Strict allowlist validator for remote OTT app / URL launches (no arbitrary shell execution).
/// </summary>
public static class OttUrlValidator
{
    private static readonly Dictionary<string, string> KnownApps = new(StringComparer.OrdinalIgnoreCase)
    {
        ["youtube"] = "https://www.youtube.com",
        ["prime_video"] = "https://www.primevideo.com",
        ["netflix"] = "https://www.netflix.com",
        ["hotstar"] = "https://www.hotstar.com",
        ["spotify"] = "https://open.spotify.com"
    };

    public static bool TryResolveKnownApp(string? appId, out string httpsUrl)
    {
        if (!string.IsNullOrWhiteSpace(appId) && KnownApps.TryGetValue(appId.Trim(), out string? url))
        {
            httpsUrl = url;
            return true;
        }
        httpsUrl = "";
        return false;
    }

    public static bool TryValidateHttpsUrl(string? rawUrl, out string normalizedHttpsUrl)
    {
        normalizedHttpsUrl = "";
        if (string.IsNullOrWhiteSpace(rawUrl))
        {
            return false;
        }
        string trimmed = rawUrl.Trim();
        if (trimmed.Any(char.IsWhiteSpace) || trimmed.Length > 2048)
        {
            return false;
        }
        if (!Uri.TryCreate(trimmed, UriKind.Absolute, out Uri? uri))
        {
            return false;
        }
        if (!string.Equals(uri.Scheme, Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }
        if (string.IsNullOrWhiteSpace(uri.Host) || !uri.Host.Contains('.'))
        {
            return false;
        }
        normalizedHttpsUrl = uri.AbsoluteUri;
        return true;
    }
}
