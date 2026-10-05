using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>
/// Sherlock (https://github.com/sherlock-project/sherlock). Also the dataset behind Investigo, vesper and sherlock-go.
/// Implements Sherlock's detection methods:
///   status_code  - 2xx means the account exists (errorCode lists extra "missing" codes)
///   message      - missing if any errorMsg appears in the body (redirects are followed)
///   response_url - redirects are not followed; 2xx means the account exists
/// </summary>
public sealed class SherlockEngine : DatasetEngine
{
    private readonly Func<string, string?>? _categoryLookup;

    /// <param name="categoryLookup">Sherlock has no categories; this maps a site key to a category from another dataset.</param>
    public SherlockEngine(Func<string, string?>? categoryLookup = null) => _categoryLookup = categoryLookup;

    public override EngineInfo Info { get; } = new()
    {
        Id = "sherlock",
        Title = "Sherlock",
        ProjectUrl = "https://github.com/sherlock-project/sherlock",
        License = "MIT",
        Description = "The original username hunter. Also the dataset behind Investigo, vesper and sherlock-go.",
    };

    public override DataSource Source { get; } = new(
        "sherlock",
        "https://raw.githubusercontent.com/sherlock-project/sherlock/HEAD/sherlock_project/resources/data.json",
        "sherlock-data.json");

    public static CheckStatus Check(JsonElement site, int status, string body)
    {
        var types = site.StrList("errorType");
        if (types.Count == 0) return CheckStatus.Unknown;
        if (types.Contains("message"))
        {
            if (site.StrList("errorMsg").Any(m => body.Contains(m, StringComparison.Ordinal))) return CheckStatus.NotFound;
            // Error pages and bot challenges (e.g. AWS WAF answers 202) are not profiles.
            if (!JsonHelpers.Is2xx(status) || status == 202) return CheckStatus.Unknown;
        }
        if (types.Contains("status_code") && (site.IntList("errorCode").Contains(status) || !JsonHelpers.Is2xx(status)))
            return CheckStatus.NotFound;
        if (types.Contains("response_url") && !JsonHelpers.Is2xx(status))
            return CheckStatus.NotFound;
        return CheckStatus.Found;
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var prop in doc.RootElement.EnumerateObject())
        {
            var site = prop.Value.Clone();
            var url = site.Str("url");
            if (site.ValueKind != JsonValueKind.Object || url is null) continue; // "$schema"
            var name = prop.Name;
            var probe = site.Str("urlProbe") ?? url;
            var follow = !site.StrList("errorType").Contains("response_url");
            var hasPayload = site.TryGetProperty("request_payload", out var payload) && payload.ValueKind != JsonValueKind.Null;
            var payloadCopy = hasPayload ? payload.Clone() : default;
            var method = site.Str("request_method") ?? (hasPayload ? "POST" : "GET");
            var headers = site.StrDict("headers");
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
                Name = name,
                Category = nsfw ? "nsfw" : _categoryLookup?.Invoke(SiteKey.For(name)) ?? "misc",
                Nsfw = nsfw,
                AcceptsUsername = regex is null ? null : u => regex.IsMatch(u),
                ProfileUrl = u => url.Replace("{}", u),
                BuildRequest = u => new ProbeRequest(probe.Replace("{}", u))
                {
                    Method = new HttpMethod(method.ToUpperInvariant()),
                    Body = hasPayload ? JsonHelpers.ReplaceInJson(payloadCopy, "{}", u) : null,
                    Headers = headers,
                    FollowRedirects = follow,
                },
                Evaluate = (r, _) => Check(site, r.Status, r.Body),
            });
        }
        return list;
    }
}
