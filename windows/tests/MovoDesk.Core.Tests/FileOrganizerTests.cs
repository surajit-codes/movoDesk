using MovoDesk.Core;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class FileOrganizerTests
{
    [Theory]
    [InlineData("photo.JPG", "Photos")]
    [InlineData("clip.mp4", "Videos")]
    [InlineData("MovoDesk.apk", "APKs")]
    [InlineData("report.pdf", "Docs")]
    [InlineData("song.flac", "Audio")]
    [InlineData("backup.tar.gz", "Archives")]
    [InlineData("mystery.bin", "Other")]
    public void Categorize_MapsExtensionsToExpectedFolders(string fileName, string expected)
    {
        Assert.Equal(expected, FileOrganizer.Categorize(fileName));
    }

    [Fact]
    public void TryResolveSafePath_AllowsNestedChildAndBlocksTraversal()
    {
        string root = Path.Combine(Path.GetTempPath(), "movodesk-safe-root");

        Assert.True(FileOrganizer.TryResolveSafePath(root, "", out string r1));
        Assert.Equal(Path.GetFullPath(root), r1);

        Assert.True(FileOrganizer.TryResolveSafePath(root, "Videos/demo.mp4", out string r2));
        Assert.StartsWith(Path.GetFullPath(root) + Path.DirectorySeparatorChar, r2);

        Assert.False(FileOrganizer.TryResolveSafePath(root, "../secret.txt", out _));
        Assert.False(FileOrganizer.TryResolveSafePath(root, "sub/../../secret.txt", out _));
        Assert.False(FileOrganizer.TryResolveSafePath(root, @"C:\Windows\System32\cmd.exe", out _));
        Assert.False(FileOrganizer.TryResolveSafePath(root, "bad\0name.txt", out _));
    }
}
