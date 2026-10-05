using System.Text.Json;

namespace Footprint.Core.Engines;

/// <summary>
/// nexfil (https://github.com/thewhiteh4t/nexfil). Ported from cli.py and its test modules:
///   default/url/subdomain: status in {200,301,302,405,418} after redirects (url: not the site root;
///   subdomain: no redirect away); method: not 404; string: data absent from the body (no redirects);
///   redirect: no Location header, or Location equals the profile URL; api: JSON with results/users/username;
///   alt: alternative URL answers 200. "headless" (Selenium) checks are skipped.
/// </summary>
public sealed class NexfilEngine : DatasetEngine
{
    private static readonly int[] Codes = [200, 301, 302, 405, 418];

    public override EngineInfo Info { get; } = new()
    {
        Id = "nexfil",
        Title = "nexfil",
        ProjectUrl = "https://github.com/thewhiteh4t/nexfil",
        License = "MIT",
        Description = "~310 sites with lightweight status, redirect and API checks.",
        DefaultEnabled = false,
    };

    public override DataSource Source { get; } = new(
        "nexfil",
        "https://raw.githubusercontent.com/thewhiteh4t/nexfil/HEAD/src/nexfil/url_store.json",
        "nexfil-url_store.json");

    private static bool IsSiteRoot(string url)
    {
        if (!Uri.TryCreate(url, UriKind.Absolute, out var u)) return false;
        return u.AbsolutePath is "" or "/" && string.IsNullOrEmpty(u.Query.Trim('?'));
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var e in doc.RootElement.EnumerateArray())
        {
            var url = e.Str("url");
            if (url is null) continue;
            var test = e.Str("test");
            if (test == "headless") continue;
            var data = e.Str("data");
            var host = Uri.TryCreate(url.Replace("{}", "x"), UriKind.Absolute, out var uri) ? uri.Host.Replace("www.", "") : url;
            string Profile(string u) => url.Replace("{}", u);
            Func<string, ProbeRequest> build = test switch
            {
                "string" or "redirect" => u => new ProbeRequest(Profile(u)),
                "api" or "alt" when data is not null => u => new ProbeRequest(data.Replace("{}", u)) { FollowRedirects = test == "api" },
                "method" => u => new ProbeRequest(Profile(u)) { FollowRedirects = true },
                _ => u => new ProbeRequest(Profile(u)) { Method = HttpMethod.Head, FollowRedirects = true },
            };
            Func<ProbeResponse, string, CheckStatus> evaluate = test switch
            {
                "string" => (r, _) => r.Status == 404 ? CheckStatus.NotFound
                    : r.Status is not (200 or 400 or 405 or 410 or 418 or 500 or 503) ? CheckStatus.Unknown
                    : r.Body.Contains(data ?? "\0", StringComparison.Ordinal) ? CheckStatus.NotFound : CheckStatus.Found,
                "redirect" => (r, u) => r.Location is null || r.Location == Profile(u) ? CheckStatus.Found : CheckStatus.NotFound,
                "api" => (r, _) => r.Status == 404 ? CheckStatus.NotFound : ApiHasUser(r.Body),
                "alt" => (r, _) => r.Status == 200 ? CheckStatus.Found : CheckStatus.NotFound,
                "method" => (r, _) => r.Status != 404 ? CheckStatus.Found : CheckStatus.NotFound,
                "url" => (r, _) => Codes.Contains(r.Status) && !IsSiteRoot(r.FinalUrl) ? CheckStatus.Found
                    : r.Status == 404 || IsSiteRoot(r.FinalUrl) ? CheckStatus.NotFound : CheckStatus.Unknown,
                "subdomain" => (r, u) => Codes.Contains(r.Status) && r.FinalUrl.TrimEnd('/') == Profile(u).TrimEnd('/') ? CheckStatus.Found
                    : CheckStatus.NotFound,
                _ => (r, _) => Codes.Contains(r.Status) ? CheckStatus.Found : r.Status == 404 ? CheckStatus.NotFound : CheckStatus.Unknown,
            };
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = host,
                ProfileUrl = Profile,
                BuildRequest = build,
                Evaluate = evaluate,
            });
        }
        return list;
    }

    private static CheckStatus ApiHasUser(string body)
    {
        try
        {
            using var doc = JsonDocument.Parse(body);
            if (doc.RootElement.ValueKind != JsonValueKind.Object) return CheckStatus.NotFound;
            foreach (var key in new[] { "results", "users", "username" })
            {
                if (!doc.RootElement.TryGetProperty(key, out var v)) continue;
                var present = v.ValueKind switch
                {
                    JsonValueKind.Array => v.GetArrayLength() > 0,
                    JsonValueKind.String => v.GetString()!.Length > 0,
                    JsonValueKind.Null or JsonValueKind.False => false,
                    JsonValueKind.Object => v.EnumerateObject().Any(),
                    _ => true,
                };
                if (present) return CheckStatus.Found;
            }
            return CheckStatus.NotFound;
        }
        catch (JsonException)
        {
            return CheckStatus.Unknown;
        }
    }
}
