using System.Text.Json;

namespace Footprint.Core.Engines;

/// <summary>
/// Linkook (https://github.com/JackJuly/linkook). Ported from scanner/site_scanner.py: request queryUrl (or
/// profileUrl), follow redirects; status outside 200-399 = not found; if notMatch strings exist, any of them
/// means not found (Match is then ignored); otherwise any Match string means found. Placeholder ^USER^.
/// </summary>
public sealed class LinkookEngine : DatasetEngine
{
    public override EngineInfo Info { get; } = new()
    {
        Id = "linkook",
        Title = "Linkook",
        ProjectUrl = "https://github.com/JackJuly/linkook",
        License = "MIT",
        Description = "64 well-known platforms with keyword rules.",
    };

    public override DataSource Source { get; } = new(
        "linkook",
        "https://raw.githubusercontent.com/JackJuly/linkook/HEAD/linkook/provider/provider.json",
        "linkook-provider.json");

    internal static CheckStatus Check(int status, string body, IReadOnlyList<string> match, IReadOnlyList<string> notMatch)
    {
        if (status is < 200 or >= 400) return CheckStatus.NotFound;
        if (notMatch.Count > 0) return notMatch.Any(m => body.Contains(m, StringComparison.Ordinal)) ? CheckStatus.NotFound : CheckStatus.Found;
        if (match.Count > 0) return match.Any(m => body.Contains(m, StringComparison.Ordinal)) ? CheckStatus.Found : CheckStatus.NotFound;
        return CheckStatus.Unknown;
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var prop in doc.RootElement.EnumerateObject())
        {
            var p = prop.Value;
            var profile = p.Str("profileUrl");
            if (profile is null || p.Bool("isUserId")) continue;
            var query = p.Str("queryUrl") ?? profile;
            List<string> match = [], notMatch = [];
            if (p.TryGetProperty("keyword", out var kw))
            {
                match = kw.StrList("Match");
                notMatch = kw.StrList("notMatch");
            }
            if (match.Count == 0 && notMatch.Count == 0) continue;
            var hasPayload = p.TryGetProperty("request_payload", out var payload) && payload.ValueKind is JsonValueKind.Object or JsonValueKind.Array;
            var payloadCopy = hasPayload ? payload.Clone() : default;
            var method = p.Str("request_method") ?? (hasPayload ? "POST" : "GET");
            var headers = p.StrDict("headers");
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = prop.Name,
                Category = "social",
                ProfileUrl = u => profile.Replace("^USER^", u),
                BuildRequest = u => new ProbeRequest(query.Replace("^USER^", u))
                {
                    Method = new HttpMethod(method.ToUpperInvariant()),
                    Body = hasPayload ? JsonHelpers.ReplaceInJson(payloadCopy, "^USER^", u) : null,
                    Headers = headers,
                    FollowRedirects = true,
                },
                Evaluate = (r, _) => Check(r.Status, r.Body, match, notMatch),
            });
        }
        return list;
    }
}
