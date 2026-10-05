using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>
/// Stalkie (https://github.com/ashendilantha/stalkie). Ported from checker/checker.go: login walls are errors;
/// scripts are stripped and text normalised; status_code: 200 scores 40 (errorCode = not found); message:
/// errorMsg absent scores 40 (present = not found); titleContains in the title +35; username at least twice +15;
/// plus the site's weight. Found when the score reaches 50.
/// </summary>
public sealed partial class StalkieEngine : DatasetEngine
{
    private static readonly string[] LoginWalls =
        ["log in to instagram", "authwall", "you must be logged in", "sign in to continue", "login to continue"];

    private static readonly string[] GenericMissing =
        ["page not found", "profile not found", "this page doesn't exist", "account doesn't exist", "user not found"];

    public override EngineInfo Info { get; } = new()
    {
        Id = "stalkie",
        Title = "Stalkie",
        ProjectUrl = "https://github.com/ashendilantha/stalkie",
        License = "MIT",
        Description = "13 major platforms with multi-signal confidence scoring.",
    };

    public override DataSource Source { get; } = new(
        "stalkie",
        "https://raw.githubusercontent.com/ashendilantha/stalkie/HEAD/sites.json",
        "stalkie-sites.json");

    [GeneratedRegex(@"<script\b[^>]*>[\s\S]*?</script>", RegexOptions.IgnoreCase)]
    private static partial Regex Scripts();

    [GeneratedRegex(@"<title[^>]*>([\s\S]*?)</title>", RegexOptions.IgnoreCase)]
    private static partial Regex Title();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();

    internal static string Normalize(string s) =>
        Spaces().Replace(WebUtility.HtmlDecode(s).ToLowerInvariant()
            .Replace('’', '\'').Replace('‘', '\'').Replace('“', '"').Replace('”', '"').Replace(' ', ' '), " ");

    internal static CheckStatus Check(JsonElement site, ProbeResponse r, string username)
    {
        var body = r.Body.Length > 65536 ? r.Body[..65536] : r.Body;
        var clean = Normalize(Scripts().Replace(body, " "));
        if (LoginWalls.Any(clean.Contains)) return CheckStatus.Unknown;
        var errorMsg = site.Str("errorMsg");
        var missing = string.IsNullOrEmpty(errorMsg) ? GenericMissing.Any(clean.Contains) : clean.Contains(Normalize(errorMsg));
        if (missing) return CheckStatus.NotFound;

        var score = 0;
        if (site.Str("errorType") == "status_code")
        {
            if (site.Int("errorCode") == r.Status) return CheckStatus.NotFound;
            if (r.Status == 200) score += 40;
        }
        else if (!string.IsNullOrEmpty(errorMsg))
        {
            score += 40;
        }
        if (site.Str("titleContains") is { Length: > 0 } tc)
        {
            var title = Title().Match(body) is { Success: true } m ? Normalize(m.Groups[1].Value) : "";
            if (title.Contains(Normalize(tc.Replace("{}", username)))) score += 35;
        }
        var lowerUser = username.ToLowerInvariant();
        var count = 0;
        for (var i = clean.IndexOf(lowerUser, StringComparison.Ordinal); i >= 0 && count < 2; i = clean.IndexOf(lowerUser, i + 1, StringComparison.Ordinal)) count++;
        if (count >= 2) score += 15;
        score = Math.Min(100, score + (site.Int("weight") ?? 0));
        return score >= 50 ? CheckStatus.Found : CheckStatus.NotFound;
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var raw in doc.RootElement.EnumerateArray())
        {
            var site = raw.Clone();
            var url = site.Str("url");
            if (url is null) continue;
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = site.Str("name") ?? url,
                Category = "social",
                ProfileUrl = u => url.Replace("{}", u),
                BuildRequest = u => new ProbeRequest(url.Replace("{}", u))
                {
                    FollowRedirects = true,
                    Headers = new Dictionary<string, string> { ["Accept"] = "text/html,application/xhtml+xml" },
                },
                Evaluate = (r, u) => Check(site, r, u),
            });
        }
        return list;
    }
}
