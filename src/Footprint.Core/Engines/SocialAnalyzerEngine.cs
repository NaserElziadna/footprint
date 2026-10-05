using System.Text.Json;

namespace Footprint.Core.Engines;

/// <summary>
/// social-analyzer (https://github.com/qeeqbox/social-analyzer). Ported from its "fast" mode
/// (app.py SocialAnalyzer.fetch_url): only "normal" detections count; each detection passes when
/// "string is in the page (case-insensitive)" equals its "return" value. 100% passing = found
/// (social-analyzer's default "good" filter), 0% = not found, anything between = unknown ("maybe").
/// </summary>
public sealed class SocialAnalyzerEngine : DatasetEngine
{
    public override EngineInfo Info { get; } = new()
    {
        Id = "social-analyzer",
        Title = "social-analyzer",
        ProjectUrl = "https://github.com/qeeqbox/social-analyzer",
        License = "AGPL-3.0",
        Description = "~1,000 sites with multi-signal detections; only 100% matches count as found. Also the list behind username_searcher.",
    };

    public override DataSource Source { get; } = new(
        "social-analyzer",
        "https://raw.githubusercontent.com/qeeqbox/social-analyzer/HEAD/data/sites.json",
        "social-analyzer-sites.json");

    internal sealed record Detection(bool Expect, string Text);

    internal static CheckStatus Check(IReadOnlyList<Detection> detections, string body, string username)
    {
        if (detections.Count == 0) return CheckStatus.Unknown;
        var lower = body.ToLowerInvariant();
        var passed = detections.Count(d => lower.Contains(d.Text.Replace("{username}", username).ToLowerInvariant()) == d.Expect);
        if (passed == detections.Count) return CheckStatus.Found;
        return passed == 0 ? CheckStatus.NotFound : CheckStatus.Unknown;
    }

    private static List<Detection> Normal(JsonElement detections, IReadOnlyDictionary<string, List<Detection>> shared)
    {
        var list = new List<Detection>();
        if (detections.ValueKind != JsonValueKind.Array) return list;
        foreach (var d in detections.EnumerateArray())
        {
            switch (d.Str("type"))
            {
                case "normal" when d.Str("string") is { Length: > 0 } text:
                    list.Add(new Detection(d.Str("return") == "true", text));
                    break;
                case "shared" when d.Str("name") is { } name && shared.TryGetValue(name, out var group):
                    list.AddRange(group);
                    break;
            }
        }
        return list;
    }

    private static string Category(string? type)
    {
        if (string.IsNullOrEmpty(type)) return "misc";
        var t = type.ToLowerInvariant();
        return t switch
        {
            _ when t.Contains("social network") => "social",
            _ when t.Contains("programming") || t.Contains("developer") => "coding",
            _ when t.Contains("games") || t.Contains("gaming") => "gaming",
            _ when t.Contains("music") => "music",
            _ when t.Contains("video") || t.Contains("tv ") || t.Contains("movies") => "video",
            _ when t.Contains("news") => "news",
            _ when t.Contains("art") || t.Contains("design") || t.Contains("photo") => "art",
            _ when t.Contains("finance") || t.Contains("crypto") => "finance",
            _ when t.Contains("shopping") || t.Contains("marketplace") => "shopping",
            _ when t.Contains("adult") => "nsfw",
            _ when t.Contains("computers") || t.Contains("technology") => "tech",
            _ when t.Contains("forum") || t.Contains("community") => "social",
            _ => "misc",
        };
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        var shared = new Dictionary<string, List<Detection>>();
        if (root.TryGetProperty("shared_detections", out var sd))
            foreach (var g in sd.EnumerateArray())
                if (g.Str("name") is { } name && g.TryGetProperty("detections", out var dets))
                    shared[name] = Normal(dets, new Dictionary<string, List<Detection>>());

        var list = new List<SiteDefinition>();
        foreach (var e in root.GetProperty("websites_entries").EnumerateArray())
        {
            var url = e.Str("url");
            if (url is null || !url.Contains("{username}")) continue;
            var detections = e.TryGetProperty("detections", out var d) ? Normal(d, shared) : [];
            if (detections.Count == 0) continue; // nothing to decide with (special JS checks only)
            var uri = Uri.TryCreate(url.Replace("{username}", "x"), UriKind.Absolute, out var u) ? u : null;
            var nsfw = e.Str("nsfw") == "true";
            var rank = e.Int("global_rank");
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = uri?.Host.Replace("www.", "") ?? url,
                Category = nsfw ? "nsfw" : Category(e.Str("type")),
                Nsfw = nsfw,
                Rank = rank is > 0 ? rank : null,
                ProfileUrl = name => url.Replace("{username}", name),
                BuildRequest = name => new ProbeRequest(url.Replace("{username}", name)) { FollowRedirects = true },
                Evaluate = (r, name) => Check(detections, r.Body, name),
            });
        }
        return list;
    }
}
