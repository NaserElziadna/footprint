using System.Text.Json;

namespace Footprint.Core.Engines;

/// <summary>
/// tookie-osint (https://github.com/Alfredredbird/tookie-osint). Ported from modules/modules.py: GET site+username,
/// follow redirects; found when the status is 200-399, the username survives in the final URL and the site's
/// errorMessage is absent (case-insensitive). tookie's dummy-username comparison is covered by Footprint's
/// control check.
/// </summary>
public sealed class TookieEngine : DatasetEngine
{
    public override EngineInfo Info { get; } = new()
    {
        Id = "tookie",
        Title = "tookie-osint",
        ProjectUrl = "https://github.com/Alfredredbird/tookie-osint",
        License = "GPL-3.0",
        Description = "~260 sites with not-found messages and redirect checks.",
    };

    public override DataSource Source { get; } = new(
        "tookie",
        "https://raw.githubusercontent.com/Alfredredbird/tookie-osint/HEAD/sites/sites.json",
        "tookie-sites.json");

    internal static CheckStatus Check(ProbeResponse r, string username, string? error)
    {
        if (r.Status is < 200 or >= 400) return CheckStatus.NotFound;
        var final = Uri.TryCreate(r.FinalUrl, UriKind.Absolute, out var u) ? (u.Host + u.PathAndQuery) : r.FinalUrl;
        if (!final.Contains(username, StringComparison.OrdinalIgnoreCase)) return CheckStatus.NotFound;
        if (string.IsNullOrWhiteSpace(error) || error is "none" or "no error message defined") return CheckStatus.Found;
        return r.Body.Contains(error, StringComparison.OrdinalIgnoreCase) ? CheckStatus.NotFound : CheckStatus.Found;
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var e in doc.RootElement.EnumerateArray())
        {
            var prefix = e.Str("site");
            if (prefix is null) continue;
            var error = e.Str("errorMessage");
            var nsfw = e.Bool("nsfw");
            var name = Uri.TryCreate(prefix, UriKind.Absolute, out var u) ? u.Host.Replace("www.", "") : prefix;
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = name,
                Category = nsfw ? "nsfw" : "misc",
                Nsfw = nsfw,
                ProfileUrl = x => prefix + x,
                BuildRequest = x => new ProbeRequest(prefix + x) { FollowRedirects = true },
                Evaluate = (r, x) => Check(r, x, error),
            });
        }
        return list;
    }
}
