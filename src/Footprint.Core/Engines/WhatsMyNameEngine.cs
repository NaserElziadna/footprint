using System.Text.Json;

namespace Footprint.Core.Engines;

/// <summary>
/// WhatsMyName (https://github.com/WebBreacher/WhatsMyName). Also the dataset behind Blackbird, Naminter,
/// recon-ng's profiler and others. Rules from the WhatsMyName format specification:
/// exists when status == e_code and e_string is in the body; missing when status == m_code and
/// m_string is in the body; anything else is unknown. Redirects are not followed.
/// </summary>
public sealed class WhatsMyNameEngine : DatasetEngine
{
    public const string NsfwCategory = "xx NSFW xx";

    public override EngineInfo Info { get; } = new()
    {
        Id = "whatsmyname",
        Title = "WhatsMyName",
        ProjectUrl = "https://github.com/WebBreacher/WhatsMyName",
        License = "CC BY-SA 4.0",
        Description = "Community-maintained site checks with categories. Also powers Blackbird, Naminter and recon-ng.",
    };

    public override DataSource Source { get; } = new(
        "whatsmyname",
        "https://raw.githubusercontent.com/WebBreacher/WhatsMyName/HEAD/wmn-data.json",
        "wmn-data.json");

    public static string NormalizeCategory(string? cat) => cat == NsfwCategory ? "nsfw" : string.IsNullOrEmpty(cat) ? "misc" : cat;

    public static CheckStatus Check(JsonElement site, int status, string body)
    {
        if (status == site.Int("e_code") && body.Contains(site.Str("e_string") ?? "", StringComparison.Ordinal))
            return CheckStatus.Found;
        if (status == site.Int("m_code") && body.Contains(site.Str("m_string") ?? "", StringComparison.Ordinal))
            return CheckStatus.NotFound;
        return CheckStatus.Unknown;
    }

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(json);
        var list = new List<SiteDefinition>();
        foreach (var raw in doc.RootElement.GetProperty("sites").EnumerateArray())
        {
            var site = raw.Clone();
            if (site.TryGetProperty("valid", out var valid) && valid.ValueKind == JsonValueKind.False) continue;
            var check = site.Str("uri_check");
            if (check is null) continue;
            var pretty = site.Str("uri_pretty") ?? check;
            var strip = site.Str("strip_bad_char") ?? "";
            var body = site.Str("post_body");
            var headers = site.StrDict("headers");
            var cat = NormalizeCategory(site.Str("cat"));
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = site.Str("name") ?? check,
                Category = cat,
                Nsfw = cat == "nsfw",
                Protection = site.StrList("protection"),
                MapUsername = strip.Length == 0 ? null : u => string.Concat(u.Where(c => !strip.Contains(c))),
                ProfileUrl = u => pretty.Replace("{account}", u),
                BuildRequest = u => new ProbeRequest(check.Replace("{account}", u))
                {
                    Method = body is null ? HttpMethod.Get : HttpMethod.Post,
                    Body = body?.Replace("{account}", u),
                    BodyContentType = headers?.GetValueOrDefault("Content-Type") ?? "application/x-www-form-urlencoded",
                    Headers = headers,
                },
                Evaluate = (r, _) => Check(site, r.Status, r.Body),
            });
        }
        return list;
    }
}
