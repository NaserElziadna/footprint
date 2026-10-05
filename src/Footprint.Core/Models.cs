using System.Text.RegularExpressions;

namespace Footprint.Core;

public enum CheckStatus
{
    Found,
    /// <summary>The response matched neither the "exists" nor the "missing" signature (blocked, captcha, changed layout).</summary>
    Unknown,
    NotFound,
    /// <summary>The username is not valid on this site, so it was not checked.</summary>
    Invalid,
    /// <summary>Network error or timeout.</summary>
    Error,
}

public sealed record SiteResult
{
    public required string Engine { get; init; }
    public required string Site { get; init; }
    public required string Url { get; init; }
    public CheckStatus Status { get; init; }
    public string Category { get; init; } = "";
    public int? HttpStatus { get; init; }
    public long? ElapsedMs { get; init; }
    public string Detail { get; init; } = "";
    public IReadOnlyList<string> Protection { get; init; } = [];
    /// <summary>Profile fields extracted from the page (e.g. full name, bio), if the engine supports it.</summary>
    public IReadOnlyDictionary<string, string> Profile { get; init; } = new Dictionary<string, string>();
}

public static partial class Username
{
    // Usernames are interpolated into URLs, including hostnames such as "{account}.blogspot.com",
    // so only characters that cannot change the target host or path structure are allowed.
    [GeneratedRegex("^[A-Za-z0-9._-]{1,64}$")]
    private static partial Regex ValidRegex();

    public static bool IsValid(string username) => ValidRegex().IsMatch(username);

    public static string Normalize(string input) => input.Trim().TrimStart('@');

    /// <summary>A random username that almost certainly does not exist anywhere (used for control checks).</summary>
    public static string RandomControl()
    {
        const string letters = "abcdefghijklmnopqrstuvwxyz";
        Span<char> chars = stackalloc char[10];
        for (var i = 0; i < 8; i++) chars[i] = letters[Random.Shared.Next(letters.Length)];
        chars[8] = (char)('0' + Random.Shared.Next(1, 10));
        chars[9] = (char)('0' + Random.Shared.Next(10));
        return new string(chars);
    }
}

public static partial class SiteKey
{
    [GeneratedRegex(@"\s*\[.*?\]\s*")]
    private static partial Regex Bracketed();

    [GeneratedRegex("[^a-z0-9]")]
    private static partial Regex NonAlnum();

    /// <summary>Normalises a site name so results from different engines can be merged.</summary>
    public static string For(string name) => NonAlnum().Replace(Bracketed().Replace(name, "").ToLowerInvariant(), "");

    /// <summary>
    /// Merge key for a result: the profile URL's host without "www." and without the username
    /// (for "{user}.example.com" sites), so "Codewars" and "codewars.com" from different engines meet.
    /// Falls back to the site name when the URL has no usable host.
    /// </summary>
    public static string For(SiteResult r, string? username)
    {
        if (!Uri.TryCreate(r.Url, UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host)) return For(r.Site);
        var labels = uri.Host.ToLowerInvariant().Split('.').ToList();
        if (labels.Count > 2 && labels[0] is "www" or "m" or "en" or "mobile") labels.RemoveAt(0);
        if (!string.IsNullOrEmpty(username) && labels.Count > 2 && labels[0] == username.ToLowerInvariant()) labels.RemoveAt(0);
        return labels.Count >= 2 ? string.Join('.', labels) : For(r.Site);
    }
}
