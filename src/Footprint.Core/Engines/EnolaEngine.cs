using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>
/// Enola (https://github.com/TheYahya/enola), a Go hunter with its own Sherlock-format snapshot. Ported from
/// enola.go: redirects are followed; status_code: errorCode = missing, else found iff 200; message: found iff no
/// errorMsg in the body; response_url: found iff the final URL does not start with errorUrl (or status 200).
/// </summary>
public sealed class EnolaEngine : DatasetEngine
{
    public override EngineInfo Info { get; } = new()
    {
        Id = "enola",
        Title = "Enola",
        ProjectUrl = "https://github.com/TheYahya/enola",
        License = "MIT",
        Description = "Sherlock-format database with Enola's own rule variations (redirect-aware).",
        DefaultEnabled = false,
    };

    public override DataSource Source { get; } = new(
        "enola",
        "https://raw.githubusercontent.com/TheYahya/enola/HEAD/data.json",
        "enola-data.json");

    internal static CheckStatus Check(JsonElement site, ProbeResponse r)
    {
        var type = site.StrList("errorType").FirstOrDefault();
        switch (type)
        {
            case "status_code":
                if (site.IntList("errorCode").Contains(r.Status)) return CheckStatus.NotFound;
                return r.Status == 200 ? CheckStatus.Found : CheckStatus.NotFound;
            case "message":
                if (site.StrList("errorMsg").Any(m => r.Body.Contains(m, StringComparison.Ordinal))) return CheckStatus.NotFound;
                return JsonHelpers.Is2xx(r.Status) ? CheckStatus.Found : CheckStatus.Unknown;
            case "response_url":
                var errorUrl = site.Str("errorUrl");
                if (string.IsNullOrEmpty(errorUrl)) return r.Status == 200 ? CheckStatus.Found : CheckStatus.NotFound;
                return r.FinalUrl.StartsWith(errorUrl, StringComparison.Ordinal) ? CheckStatus.NotFound : CheckStatus.Found;
            default:
                return CheckStatus.Unknown;
        }
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var prop in doc.RootElement.EnumerateObject())
        {
            var site = prop.Value.Clone();
            var url = site.Str("url");
            if (site.ValueKind != JsonValueKind.Object || url is null) continue;
            var probe = site.Str("urlProbe") ?? url;
            var hasPayload = site.TryGetProperty("request_payload", out var payload) && payload.ValueKind != JsonValueKind.Null;
            var payloadCopy = hasPayload ? payload.Clone() : default;
            Regex? regex = null;
            if (site.Str("regexCheck") is { } pattern)
            {
                try { regex = new Regex(pattern, RegexOptions.None, TimeSpan.FromMilliseconds(200)); }
                catch (ArgumentException) { }
            }
            var nsfw = site.Bool("isNSFW");
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = prop.Name,
                Category = nsfw ? "nsfw" : "misc",
                Nsfw = nsfw,
                AcceptsUsername = regex is null ? null : u => regex.IsMatch(u),
                ProfileUrl = u => url.Replace("{}", u),
                BuildRequest = u => new ProbeRequest(probe.Replace("{}", u))
                {
                    Method = new HttpMethod((site.Str("request_method") ?? "GET").ToUpperInvariant()),
                    Body = hasPayload ? JsonHelpers.ReplaceInJson(payloadCopy, "{}", u) : null,
                    Headers = site.StrDict("headers"),
                    FollowRedirects = true,
                },
                Evaluate = (r, _) => Check(site, r),
            });
        }
        return list;
    }
}
