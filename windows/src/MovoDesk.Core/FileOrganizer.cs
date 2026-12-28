namespace MovoDesk.Core;

public sealed record SharedFileEntry(
    string Name,
    string RelativePath,
    bool IsDirectory,
    long SizeBytes,
    string Category,
    DateTimeOffset LastModifiedUtc);

/// <summary>
/// Organizes received files into extension-based subfolders and guards
/// all two-way file browser operations against path-traversal escapes.
/// </summary>
public static class FileOrganizer
{
    public static readonly string[] Categories =
        ["Photos", "Videos", "APKs", "Docs", "Audio", "Archives", "Other"];

    public static string Categorize(string fileName)
    {
        string ext = Path.GetExtension(fileName).TrimStart('.').ToLowerInvariant();
        return ext switch
        {
            "jpg" or "jpeg" or "png" or "gif" or "webp" or "bmp" or "heic" or "heif" or "svg" or "raw" or "dng" => "Photos",
            "mp4" or "mkv" or "mov" or "avi" or "webm" or "wmv" or "flv" or "m4v" or "3gp" => "Videos",
            "apk" or "xapk" or "apks" or "aab" => "APKs",
            "pdf" or "doc" or "docx" or "xls" or "xlsx" or "ppt" or "pptx" or "txt" or "md" or "csv" or "json" or "xml" or "rtf" => "Docs",
            "mp3" or "wav" or "flac" or "aac" or "ogg" or "m4a" or "opus" or "wma" => "Audio",
            "zip" or "rar" or "7z" or "tar" or "gz" or "bz2" or "xz" => "Archives",
            _ => "Other"
        };
    }

    public static string GetReceivedRoot()
    {
        string dir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.UserProfile),
            "Downloads",
            "MovoDesk");
        Directory.CreateDirectory(dir);
        return dir;
    }

    public static string GetCategoryFolder(string fileName)
    {
        string category = Categorize(fileName);
        string dir = Path.Combine(GetReceivedRoot(), category);
        Directory.CreateDirectory(dir);
        return dir;
    }

    public static IReadOnlyDictionary<string, string> GetAllowedRoots()
    {
        string profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        return new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        {
            ["Downloads"] = Path.Combine(profile, "Downloads"),
            ["Documents"] = Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments),
            ["Pictures"] = Environment.GetFolderPath(Environment.SpecialFolder.MyPictures),
            ["Videos"] = Environment.GetFolderPath(Environment.SpecialFolder.MyVideos),
            ["Desktop"] = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory)
        };
    }

    /// <summary>
    /// Resolves a relative path strictly inside allowedRoot. Rejects '..', absolute paths,
    /// null bytes, drive prefixes, and sibling-prefix escapes (e.g., Downloads2).
    /// </summary>
    public static bool TryResolveSafePath(string allowedRoot, string? relativePath, out string fullPath)
    {
        fullPath = string.Empty;
        if (string.IsNullOrWhiteSpace(allowedRoot)) return false;

        string rootFull = Path.GetFullPath(allowedRoot)
            .TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string rootWithSep = rootFull + Path.DirectorySeparatorChar;

        if (string.IsNullOrWhiteSpace(relativePath) || relativePath == "/" || relativePath == "\\")
        {
            fullPath = rootFull;
            return true;
        }

        if (relativePath.Contains('\0') || Path.IsPathRooted(relativePath))
        {
            return false;
        }

        string normalized = relativePath
            .Replace('/', Path.DirectorySeparatorChar)
            .Replace('\\', Path.DirectorySeparatorChar)
            .TrimStart(Path.DirectorySeparatorChar);

        if (normalized.Split(Path.DirectorySeparatorChar).Any(seg => seg == ".."))
        {
            return false;
        }

        string candidate;
        try
        {
            candidate = Path.GetFullPath(Path.Combine(rootFull, normalized));
        }
        catch
        {
            return false;
        }

        bool isInside = string.Equals(candidate, rootFull, StringComparison.OrdinalIgnoreCase) ||
                        candidate.StartsWith(rootWithSep, StringComparison.OrdinalIgnoreCase);
        if (!isInside) return false;

        fullPath = candidate;
        return true;
    }

    public static IReadOnlyList<SharedFileEntry> ListReceivedFiles(string categoryFilter = "All")
    {
        string root = GetReceivedRoot();
        var results = new List<SharedFileEntry>();
        foreach (string file in Directory.EnumerateFiles(root, "*", SearchOption.AllDirectories))
        {
            if (file.EndsWith(".part", StringComparison.OrdinalIgnoreCase)) continue;
            var info = new FileInfo(file);
            string cat = Categorize(info.Name);
            if (!string.Equals(categoryFilter, "All", StringComparison.OrdinalIgnoreCase) &&
                !string.Equals(categoryFilter, cat, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            string rel = Path.GetRelativePath(root, file).Replace('\\', '/');
            results.Add(new SharedFileEntry(
                info.Name,
                rel,
                IsDirectory: false,
                info.Length,
                cat,
                info.LastWriteTimeUtc));
        }
        return results.OrderByDescending(f => f.LastModifiedUtc).ToList();
    }

    /// <summary>
    /// Moves any previously received loose files in Downloads\MovoDesk\ root into their
    /// category subfolders without overwriting existing files.
    /// </summary>
    public static int OrganizeExistingRootFiles()
    {
        string root = GetReceivedRoot();
        int moved = 0;
        foreach (string file in Directory.EnumerateFiles(root, "*", SearchOption.TopDirectoryOnly))
        {
            if (file.EndsWith(".part", StringComparison.OrdinalIgnoreCase)) continue;
            string name = Path.GetFileName(file);
            string destDir = GetCategoryFolder(name);
            string destPath = Path.Combine(destDir, name);
            if (File.Exists(destPath))
            {
                string stem = Path.GetFileNameWithoutExtension(name);
                string ext = Path.GetExtension(name);
                for (int i = 1; i < 10_000; i++)
                {
                    string candidate = Path.Combine(destDir, $"{stem} ({i}){ext}");
                    if (!File.Exists(candidate))
                    {
                        destPath = candidate;
                        break;
                    }
                }
            }
            try
            {
                File.Move(file, destPath);
                moved++;
            }
            catch
            {
                // Skip locked files.
            }
        }
        return moved;
    }

    public static IReadOnlyList<SharedFileEntry> ListDirectory(string rootKey, string? relativePath)
    {
        if (!GetAllowedRoots().TryGetValue(rootKey, out string? rootPath))
        {
            return [];
        }
        if (!TryResolveSafePath(rootPath, relativePath, out string targetDir) || !Directory.Exists(targetDir))
        {
            return [];
        }

        var entries = new List<SharedFileEntry>();
        try
        {
            foreach (var dir in Directory.EnumerateDirectories(targetDir))
            {
                var info = new DirectoryInfo(dir);
                if (info.Attributes.HasFlag(FileAttributes.Hidden) || info.Attributes.HasFlag(FileAttributes.System))
                    continue;
                string rel = Path.GetRelativePath(rootPath, dir).Replace('\\', '/');
                entries.Add(new SharedFileEntry(info.Name, rel, true, 0, "Folder", info.LastWriteTimeUtc));
            }
            foreach (var file in Directory.EnumerateFiles(targetDir))
            {
                var info = new FileInfo(file);
                if (info.Attributes.HasFlag(FileAttributes.Hidden) || info.Attributes.HasFlag(FileAttributes.System))
                    continue;
                string rel = Path.GetRelativePath(rootPath, file).Replace('\\', '/');
                entries.Add(new SharedFileEntry(info.Name, rel, false, info.Length, Categorize(info.Name), info.LastWriteTimeUtc));
            }
        }
        catch
        {
            // Ignore unreadable protected entries inside user folders.
        }
        return entries.OrderByDescending(e => e.IsDirectory).ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase).ToList();
    }

    public static string GetMimeType(string fileName)
    {
        string ext = Path.GetExtension(fileName).TrimStart('.').ToLowerInvariant();
        return ext switch
        {
            "mp4" or "m4v" => "video/mp4",
            "webm" => "video/webm",
            "mkv" => "video/x-matroska",
            "mov" => "video/quicktime",
            "mp3" => "audio/mpeg",
            "wav" => "audio/wav",
            "flac" => "audio/flac",
            "ogg" => "audio/ogg",
            "m4a" => "audio/mp4",
            "png" => "image/png",
            "jpg" or "jpeg" => "image/jpeg",
            "gif" => "image/gif",
            "webp" => "image/webp",
            "pdf" => "application/pdf",
            "txt" or "md" => "text/plain",
            _ => "application/octet-stream"
        };
    }

    public static string FormatBytes(long bytes) => bytes switch
    {
        >= 1L << 30 => $"{bytes / (double)(1L << 30):F2} GB",
        >= 1L << 20 => $"{bytes / (double)(1L << 20):F1} MB",
        >= 1L << 10 => $"{bytes / (double)(1L << 10):F0} KB",
        _ => $"{bytes} B"
    };
}
