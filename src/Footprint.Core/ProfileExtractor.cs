using System.Net;
using System.Text.RegularExpressions;

namespace Footprint.Core;

/// <summary>
/// Pulls a display name, bio and avatar from a found profile page's Open Graph / Twitter / meta tags.
/// A lightweight stand-in for Maigret's socid_extractor, used for every engine.
/// </summary>
public static partial class ProfileExtractor
{
    [GeneratedRegex(@"<meta\s+[^>]*?(?:property|name)\s*=\s*[""'](?<key>og:title|og:description|twitter:title|twitter:description|description)[""'][^>]*?content\s*=\s*[""'](?<value>[^""']{1,600})[""']", RegexOptions.IgnoreCase)]
    private static partial Regex MetaPropertyFirst();

    [GeneratedRegex(@"<meta\s+[^>]*?content\s*=\s*[""'](?<value>[^""']{1,600})[""'][^>]*?(?:property|name)\s*=\s*[""'](?<key>og:title|og:description|twitter:title|twitter:description|description)[""']", RegexOptions.IgnoreCase)]
    private static partial Regex MetaContentFirst();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();

    public static IReadOnlyDictionary<string, string> FromHtml(string body)
    {
        var result = new Dictionary<string, string>();
        if (body.Length == 0 || body.TrimStart().StartsWith('{') || body.TrimStart().StartsWith('[')) return result;
        var head = body.Length > 200_000 ? body[..200_000] : body;
        var tags = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (Match m in MetaPropertyFirst().Matches(head)) tags.TryAdd(m.Groups["key"].Value, Clean(m.Groups["value"].Value));
        foreach (Match m in MetaContentFirst().Matches(head)) tags.TryAdd(m.Groups["key"].Value, Clean(m.Groups["value"].Value));

        var name = tags.GetValueOrDefault("og:title") ?? tags.GetValueOrDefault("twitter:title");
        var bio = tags.GetValueOrDefault("og:description") ?? tags.GetValueOrDefault("twitter:description") ?? tags.GetValueOrDefault("description");
        if (!string.IsNullOrWhiteSpace(name)) result["name"] = Trim(name, 120);
        if (!string.IsNullOrWhiteSpace(bio) && bio != name) result["bio"] = Trim(bio, 240);
        return result;
    }

    private static string Clean(string s) => Spaces().Replace(WebUtility.HtmlDecode(s), " ").Trim();

    private static string Trim(string s, int max) => s.Length <= max ? s : s[..(max - 1)].TrimEnd() + "…";
}
